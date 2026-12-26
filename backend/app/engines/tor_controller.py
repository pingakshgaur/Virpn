"""Tor process lifecycle & ControlPort controller.

Speaks the official Tor Control Protocol (control-spec.txt) over 127.0.0.1:9051:
  - AUTHENTICATE (cookie auth)
  - GETINFO status/bootstrap-phase
  - GETINFO circuit-status
  - GETINFO ns/id/<fingerprint>     (real relay IP & nickname)
  - GETINFO ip-to-country/<ip>      (offline Tor GeoIP country resolution)
  - SIGNAL NEWNYM                   (instant new 3-hop onion identity)
  - SETCONF ExitNodes={cc} StrictNodes=1

Falls back cleanly to Simulation Mode only when binaries are absent or forced.
"""

from __future__ import annotations

import asyncio
import os
import random
import secrets
import subprocess
from datetime import datetime, timezone
from pathlib import Path

from ..config import settings
from ..models import CircuitHop, CircuitInfo

_COUNTRY_NAMES: dict[str, str] = {
    "AT": "Austria",
    "AU": "Australia",
    "BE": "Belgium",
    "BG": "Bulgaria",
    "BR": "Brazil",
    "CA": "Canada",
    "CH": "Switzerland",
    "CZ": "Czechia",
    "DE": "Germany",
    "DK": "Denmark",
    "EE": "Estonia",
    "ES": "Spain",
    "FI": "Finland",
    "FR": "France",
    "GB": "United Kingdom",
    "HK": "Hong Kong",
    "HU": "Hungary",
    "IE": "Ireland",
    "IN": "India",
    "IS": "Iceland",
    "IT": "Italy",
    "JP": "Japan",
    "KR": "South Korea",
    "LU": "Luxembourg",
    "LV": "Latvia",
    "MD": "Moldova",
    "NL": "Netherlands",
    "NO": "Norway",
    "PL": "Poland",
    "PT": "Portugal",
    "RO": "Romania",
    "RU": "Russia",
    "SE": "Sweden",
    "SG": "Singapore",
    "SI": "Slovenia",
    "SK": "Slovakia",
    "UA": "Ukraine",
    "US": "United States",
}

_SIM_GUARDS = [
    ("NyxGuard01", "185.220.101.14", "DE", "Germany"),
    ("NordicRelay7", "193.11.114.43", "SE", "Sweden"),
    ("HelvetiaEntry", "178.17.174.12", "CH", "Switzerland"),
]
_SIM_MIDDLES = [
    ("AmberMiddle", "95.216.107.88", "FI", "Finland"),
    ("TulipHop", "109.70.100.31", "NL", "Netherlands"),
    ("ViennaNode", "185.100.87.202", "AT", "Austria"),
]
_SIM_EXITS = [
    ("ZurichExit", "185.220.102.240", "CH", "Switzerland"),
    ("AmsterdamExit", "109.70.100.64", "NL", "Netherlands"),
    ("FrankfurtExit", "185.220.101.192", "DE", "Germany"),
    ("NewYorkExit", "204.85.191.30", "US", "United States"),
    ("TokyoExit", "133.18.198.41", "JP", "Japan"),
    ("ReykjavikExit", "185.112.145.98", "IS", "Iceland"),
]


class TorController:
    def __init__(self) -> None:
        self._proc: asyncio.subprocess.Process | None = None
        self._running: bool = False
        self._bootstrap_progress: int = 0
        self._exit_country: str = "ANY"
        self._sim_circuit_counter: int = 100
        self._sim_circuit: CircuitInfo | None = None

    @property
    def is_running(self) -> bool:
        return self._running

    @property
    def bootstrap_progress(self) -> int:
        return self._bootstrap_progress

    def _data_dir(self) -> Path:
        path = settings.runtime_dir / "tor-data"
        path.mkdir(parents=True, exist_ok=True)
        return path

    def _torrc_path(self) -> Path:
        settings.runtime_dir.mkdir(parents=True, exist_ok=True)
        return settings.runtime_dir / "torrc"

    def write_torrc(self, exit_country: str = "ANY") -> Path:
        """Generate a strict local torrc using cookie authentication and bundled GeoIP."""
        data_dir = self._data_dir()
        # Purge stale consensus caches (> 48h) so Tor always fetches fresh relays after idle periods
        now_ts = datetime.now(timezone.utc).timestamp()
        for cname in ("cached-microdesc-consensus", "cached-consensus"):
            cpath = data_dir / cname
            if cpath.is_file() and (now_ts - cpath.stat().st_mtime) > 48 * 3600:
                for p in data_dir.iterdir():
                    if p.is_file() and (p.name.startswith("cached-") or p.name == "state"):
                        p.unlink(missing_ok=True)
                break
        lines = [
            f'DataDirectory "{data_dir.as_posix()}"',
            f"SocksPort 127.0.0.1:{settings.tor_socks_port}",
            f"DNSPort 127.0.0.1:{settings.tor_dns_port}",
            f"ControlPort 127.0.0.1:{settings.tor_control_port}",
            "CookieAuthentication 1",
            "ClientOnly 1",
            "AvoidDiskWrites 1",
        ]

        # Wire bundled GeoIP databases if present so ip-to-country works offline
        tor_root = settings.tor_binary.parent
        geoip = tor_root / "data" / "geoip"
        geoip6 = tor_root / "data" / "geoip6"
        if geoip.is_file():
            lines.append(f'GeoIPFile "{geoip.as_posix()}"')
        if geoip6.is_file():
            lines.append(f'GeoIPv6File "{geoip6.as_posix()}"')

        cc = exit_country.strip().upper()
        if cc and cc != "ANY" and len(cc) == 2 and cc.isalpha():
            lines.append(f"ExitNodes {{{cc}}}")
            lines.append("StrictNodes 1")

        torrc = self._torrc_path()
        torrc.write_text("\n".join(lines) + "\n", encoding="utf-8")
        return torrc

    async def start(self, exit_country: str = "ANY") -> None:
        self._exit_country = exit_country.upper()
        self.write_torrc(self._exit_country)

        if settings.simulation_mode:
            self._running = True
            self._bootstrap_progress = 100
            self._sim_circuit = self._build_sim_circuit(self._exit_country)
            return

        if self._proc and self._proc.returncode is None:
            return

        torrc = self._torrc_path()
        creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0) if os.name == "nt" else 0
        self._proc = await asyncio.create_subprocess_exec(
            str(settings.tor_binary),
            "-f",
            str(torrc),
            cwd=str(settings.tor_binary.parent),
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
            creationflags=creationflags,
        )
        self._running = True
        self._bootstrap_progress = 10

        # Wait up to 45s for Tor ControlPort bootstrap to reach 100%
        for _ in range(90):
            if self._proc.returncode is not None:
                out = (await self._proc.stdout.read()).decode(errors="ignore") if self._proc.stdout else ""
                err = (await self._proc.stderr.read()).decode(errors="ignore") if self._proc.stderr else ""
                self._running = False
                raise RuntimeError(f"tor.exe exited unexpectedly: {(err or out)[-400:]}")
            progress = await self._query_bootstrap_progress()
            if progress is not None:
                self._bootstrap_progress = progress
                if progress >= 100:
                    return
            await asyncio.sleep(0.5)

        if self._bootstrap_progress < 100:
            raise RuntimeError(
                f"Tor timed out while bootstrapping (stuck at {self._bootstrap_progress}%). "
                "Your network may be slow or blocking direct Tor relays."
            )

    async def stop(self) -> None:
        self._running = False
        self._bootstrap_progress = 0
        self._sim_circuit = None
        if self._proc and self._proc.returncode is None:
            self._proc.terminate()
            try:
                await asyncio.wait_for(self._proc.wait(), timeout=5.0)
            except asyncio.TimeoutError:
                self._proc.kill()
        self._proc = None

    async def rotate_identity(self) -> CircuitInfo | None:
        """Send SIGNAL NEWNYM to establish a fresh 3-hop Tor circuit."""
        if not self._running:
            return None

        if settings.simulation_mode:
            self._sim_circuit = self._build_sim_circuit(self._exit_country)
            return self._sim_circuit

        await self._send_control_command("SIGNAL NEWNYM")
        await asyncio.sleep(1.5)
        return await self.get_active_circuit()

    async def set_exit_country(self, country_code: str) -> None:
        self._exit_country = country_code.strip().upper() or "ANY"
        self.write_torrc(self._exit_country)
        if not self._running:
            return

        if settings.simulation_mode:
            self._sim_circuit = self._build_sim_circuit(self._exit_country)
            return

        if self._exit_country == "ANY":
            await self._send_control_command("RESETCONF ExitNodes StrictNodes")
        else:
            await self._send_control_command(
                f"SETCONF ExitNodes={{{self._exit_country}}} StrictNodes=1"
            )
        await self._send_control_command("SIGNAL NEWNYM")

    async def lookup_ip_country(self, ip: str) -> str | None:
        """Resolve an IPv4 address to a country name via Tor's offline GeoIP database."""
        if not self._running or not ip:
            return None
        try:
            geo_resp = await self._send_control_command(f"GETINFO ip-to-country/{ip}")
            for line in geo_resp.splitlines():
                if f"ip-to-country/{ip}=" in line:
                    code = line.split("=", 1)[1].strip().upper()
                    if len(code) == 2 and code.isalpha() and code != "??":
                        return _COUNTRY_NAMES.get(code, code)
        except Exception:
            pass
        return None

    async def get_active_circuit(self, preferred_exit_ip: str | None = None) -> CircuitInfo | None:
        if not self._running:
            return None

        if settings.simulation_mode:
            if self._sim_circuit is None:
                self._sim_circuit = self._build_sim_circuit(self._exit_country)
            return self._sim_circuit

        raw = await self._send_control_command("GETINFO circuit-status")
        return await self._resolve_best_built_circuit(raw, preferred_exit_ip=preferred_exit_ip)

    async def _query_bootstrap_progress(self) -> int | None:
        try:
            resp = await self._send_control_command("GETINFO status/bootstrap-phase")
        except (OSError, RuntimeError):
            return None
        for token in resp.split():
            if token.startswith("PROGRESS="):
                try:
                    return int(token.split("=", 1)[1])
                except ValueError:
                    return None
        return None

    async def _send_control_command(self, command: str) -> str:
        """Async Tor ControlPort client using cookie authentication."""
        reader, writer = await asyncio.open_connection("127.0.0.1", settings.tor_control_port)
        try:
            cookie_path = self._data_dir() / "control_auth_cookie"
            cookie_hex = cookie_path.read_bytes().hex() if cookie_path.is_file() else ""
            writer.write(f"AUTHENTICATE {cookie_hex}\r\n".encode("ascii"))
            await writer.drain()
            auth_resp = (await reader.readline()).decode("utf-8", errors="ignore")
            if not auth_resp.startswith("250"):
                raise RuntimeError(f"Tor ControlPort auth failed: {auth_resp.strip()}")

            writer.write(f"{command}\r\n".encode("ascii"))
            await writer.drain()

            lines: list[str] = []
            while True:
                line = (await reader.readline()).decode("utf-8", errors="ignore")
                if not line:
                    break
                lines.append(line.rstrip("\r\n"))
                if line.startswith("250 ") or line.startswith("5"):
                    break
            return "\n".join(lines)
        finally:
            writer.close()
            await writer.wait_closed()

    async def _lookup_relay(self, fingerprint: str, fallback_nick: str) -> tuple[str, str, str, str]:
        """Resolve a Tor relay's real IP and GeoIP country via ControlPort."""
        ip = "Tor Relay"
        nick = fallback_nick
        cc = "--"
        country_name = "Tor Network"

        try:
            ns_resp = await self._send_control_command(f"GETINFO ns/id/{fingerprint}")
            for line in ns_resp.splitlines():
                if line.startswith("r "):
                    # Format: r <nickname> <identity> <digest> <date> <time> <IP> <ORPort> <DirPort>
                    fields = line.split()
                    if len(fields) >= 7:
                        nick = fields[1]
                        ip = fields[6]
                    break
        except Exception:
            pass

        if ip != "Tor Relay":
            try:
                geo_resp = await self._send_control_command(f"GETINFO ip-to-country/{ip}")
                for line in geo_resp.splitlines():
                    if f"ip-to-country/{ip}=" in line:
                        code = line.split("=", 1)[1].strip().upper()
                        if len(code) == 2 and code.isalpha() and code != "??":
                            cc = code
                            country_name = _COUNTRY_NAMES.get(code, code)
                        break
            except Exception:
                pass

        return nick, ip, cc, country_name

    async def _resolve_best_built_circuit(
        self, raw: str, preferred_exit_ip: str | None = None
    ) -> CircuitInfo | None:
        candidates: list[tuple[int, str, list[str]]] = []
        for line in raw.splitlines():
            clean = line.removeprefix("250+circuit-status=").removeprefix("250-circuit-status=").strip()
            parts = clean.split()
            if len(parts) >= 3 and parts[1] == "BUILT" and "$" in parts[2]:
                circuit_id = parts[0]
                hop_tokens = parts[2].split(",")
                if len(hop_tokens) < 3:
                    continue
                # Prefer PURPOSE=GENERAL or CONFLUX_LINKED 3-hop circuits
                priority = 2 if ("PURPOSE=GENERAL" in clean or "CONFLUX_LINKED" in clean) else 1
                candidates.append((priority, circuit_id, hop_tokens[:3]))

        if not candidates:
            return None

        candidates.sort(key=lambda item: (item[0], int(item[1]) if item[1].isdigit() else 0), reverse=True)

        # Check top few candidates to prefer the circuit matching our verified exit IP if available
        roles = ("guard", "middle", "exit")
        first_resolved: CircuitInfo | None = None
        for _, circuit_id, hop_tokens in candidates[:4]:
            hops: list[CircuitHop] = []
            for idx, token in enumerate(hop_tokens):
                fp, _, raw_nick = token.lstrip("$").partition("~")
                nick, ip, cc, country_name = await self._lookup_relay(fp, raw_nick or f"Relay-{idx + 1}")
                hops.append(
                    CircuitHop(
                        role=roles[idx],
                        nickname=nick,
                        fingerprint=fp[:16],
                        ip=ip,
                        country_code=cc,
                        country_name=country_name,
                    )
                )
            info = CircuitInfo(
                circuit_id=circuit_id,
                status="BUILT",
                hops=hops,
                built_at=datetime.now(timezone.utc).isoformat(),
            )
            if first_resolved is None:
                first_resolved = info
            if preferred_exit_ip and hops[-1].ip == preferred_exit_ip:
                return info

        return first_resolved

    def _build_sim_circuit(self, exit_country: str) -> CircuitInfo:
        self._sim_circuit_counter += 1
        guard = random.choice(_SIM_GUARDS)
        middle = random.choice(_SIM_MIDDLES)

        matching_exits = [e for e in _SIM_EXITS if e[2] == exit_country]
        exit_node = random.choice(matching_exits or _SIM_EXITS)

        hops = [
            CircuitHop(
                role="guard",
                nickname=guard[0],
                fingerprint=secrets.token_hex(8).upper(),
                ip=guard[1],
                country_code=guard[2],
                country_name=guard[3],
            ),
            CircuitHop(
                role="middle",
                nickname=middle[0],
                fingerprint=secrets.token_hex(8).upper(),
                ip=middle[1],
                country_code=middle[2],
                country_name=middle[3],
            ),
            CircuitHop(
                role="exit",
                nickname=exit_node[0],
                fingerprint=secrets.token_hex(8).upper(),
                ip=exit_node[1],
                country_code=exit_node[2],
                country_name=exit_node[3],
            ),
        ]
        return CircuitInfo(
            circuit_id=f"sim-{self._sim_circuit_counter}",
            status="BUILT (SIMULATED)",
            hops=hops,
            built_at=datetime.now(timezone.utc).isoformat(),
        )
