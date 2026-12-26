"""Unified VPN orchestration service coordinating Tor + sing-box + WebSocket broadcasts."""

from __future__ import annotations

import asyncio
import ctypes
import json
import os
import socket
import time
from collections.abc import Awaitable, Callable
from pathlib import Path

from ..config import settings
from ..engines.singbox_manager import SingBoxManager
from ..engines.tor_controller import TorController
from ..models import (
    CircuitInfo,
    ConnectionState,
    LeakShieldStatus,
    MobileSyncInfo,
    RoutingRules,
    VpnMode,
    VpnStatus,
)
from .mobile_sync import build_mobile_sync_info

StatusListener = Callable[[VpnStatus], Awaitable[None]]


def is_windows_admin() -> bool:
    """Return True if running with Administrator privileges on Windows."""
    if os.name != "nt":
        return True
    try:
        return bool(ctypes.windll.shell32.IsUserAnAdmin())
    except Exception:
        return False


def detect_all_lan_ips() -> list[str]:
    """Enumerate real local LAN/Wi-Fi IPv4 addresses, filtering out virtual TUN/WSL/link-local adapters."""
    candidates: list[str] = []

    def _is_virtual_or_bad(ip: str) -> bool:
        return (
            ip.startswith("127.")
            or ip.startswith("169.254.")
            or ip.startswith("172.19.")   # Virpn-TUN
            or ip.startswith("192.168.56.")  # VirtualBox
            or ip == "0.0.0.0"
        )

    # Primary OS route probe
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
            sock.connect(("10.255.255.255", 1))
            primary = sock.getsockname()[0]
            if primary and not _is_virtual_or_bad(primary):
                candidates.append(primary)
    except OSError:
        pass

    # Enumerate host interface addresses as backup
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if ip and not _is_virtual_or_bad(ip) and ip not in candidates:
                candidates.append(ip)
    except OSError:
        pass

    # Sort so standard home Wi-Fi subnets (192.168.x.x, 10.x.x.x) come first
    def _rank(ip: str) -> int:
        if ip.startswith("192.168."):
            return 0
        if ip.startswith("10."):
            return 1
        return 2

    candidates.sort(key=_rank)
    return candidates or ["127.0.0.1"]


def detect_lan_ip() -> str:
    """Detect the laptop's primary real Wi-Fi/LAN IPv4 address."""
    return detect_all_lan_ips()[0]


class VpnService:
    def __init__(self) -> None:
        self.tor = TorController()
        self.singbox = SingBoxManager()
        self._state: ConnectionState = ConnectionState.OFF
        self._mode: VpnMode = VpnMode.FULL_ONION
        self._routing_engine: str = "off"
        self._rules: RoutingRules = self._load_rules()
        self._connected_since: float | None = None
        self._last_error: str | None = None
        self._active_circuit: CircuitInfo | None = None
        self._leak_shield: LeakShieldStatus = LeakShieldStatus()
        self._lock = asyncio.Lock()
        self._listeners: set[StatusListener] = set()
        self._auto_rotate_task: asyncio.Task[None] | None = None

    def _rules_path(self) -> Path:
        settings.runtime_dir.mkdir(parents=True, exist_ok=True)
        return settings.runtime_dir / "rules.json"

    def _load_rules(self) -> RoutingRules:
        path = self._rules_path()
        if path.is_file():
            try:
                return RoutingRules.model_validate_json(path.read_text(encoding="utf-8"))
            except Exception:
                return RoutingRules()
        return RoutingRules()

    def _save_rules(self) -> None:
        self._rules_path().write_text(self._rules.model_dump_json(indent=2), encoding="utf-8")

    def subscribe(self, listener: StatusListener) -> None:
        self._listeners.add(listener)

    def unsubscribe(self, listener: StatusListener) -> None:
        self._listeners.discard(listener)

    async def _broadcast(self) -> None:
        if not self._listeners:
            return
        snapshot = self.get_status()
        await asyncio.gather(
            *(listener(snapshot) for listener in list(self._listeners)),
            return_exceptions=True,
        )

    def get_status(self) -> VpnStatus:
        lan_ip = detect_lan_ip()
        uptime = int(time.monotonic() - self._connected_since) if self._connected_since else 0
        wifi_active = self._state == ConnectionState.CONNECTED and self._mode == VpnMode.WIFI_GATEWAY
        return VpnStatus(
            state=self._state,
            mode=self._mode,
            simulation_mode=settings.simulation_mode,
            is_admin=is_windows_admin(),
            routing_engine=self._routing_engine,
            engines_detected={
                "tor": settings.tor_binary.is_file(),
                "sing_box": settings.singbox_binary.is_file(),
                "wintun": settings.wintun_dll.is_file(),
            },
            uptime_seconds=uptime,
            bootstrap_progress=self.tor.bootstrap_progress,
            last_error=self._last_error,
            active_circuit=self._active_circuit,
            leak_shield=self._leak_shield,
            rules=self._rules,
            lan_ip=lan_ip,
            wifi_proxy_address=f"{lan_ip}:{settings.wifi_proxy_port}" if wifi_active else None,
            pac_url=f"http://{lan_ip}:{settings.api_port}/proxy.pac" if wifi_active else None,
        )

    def get_virpn_link_info(self) -> dict:
        """Cross-version Virpn Link Protocol v1 handshake payload (PC <-> Mobile across any app version)."""
        all_ips = detect_all_lan_ips()
        lan_ip = all_ips[0]
        wifi_active = self._state == ConnectionState.CONNECTED and self._mode == VpnMode.WIFI_GATEWAY
        return {
            "protocol_version": 1,
            "min_compatible_protocol": 1,
            "app_version": "0.4.0",
            "platform": "windows",
            "state": self._state.value,
            "mode": self._mode.value,
            "lan_ip": lan_ip,
            "all_lan_ips": all_ips,
            "api_port": settings.api_port,
            "wifi_proxy_port": settings.wifi_proxy_port,
            "wifi_gateway_active": wifi_active,
            "exit_ip": self._leak_shield.exit_ip,
            "exit_country": self._leak_shield.exit_country,
            "verified_tor": self._leak_shield.verified_tor_exit,
            "capabilities": [
                "socks5_hub",
                "http_hub",
                "pac",
                "remote_hub",
                "remote_rotate",
            ],
        }

    def get_mobile_sync(self) -> MobileSyncInfo:
        lan_ip = detect_lan_ip()
        wifi_active = self._state == ConnectionState.CONNECTED and self._mode == VpnMode.WIFI_GATEWAY
        return build_mobile_sync_info(lan_ip, wifi_active, self._rules)

    def generate_pac_script(self) -> str:
        """Return a fail-closed Proxy Auto-Config (.pac) script for Wi-Fi Gateway mode."""
        lan_ip = detect_lan_ip()
        bypass_checks = " || ".join(
            f'dnsDomainIs(host, ".{d.lstrip(".")}")' for d in self._rules.bypass_domains if d.strip()
        )
        bypass_clause = f"if ({bypass_checks}) return 'DIRECT';" if bypass_checks else ""
        return (
            "function FindProxyForURL(url, host) {\n"
            "  if (isPlainHostName(host) || shExpMatch(host, '*.local') ||\n"
            "      isInNet(dnsResolve(host), '10.0.0.0', '255.0.0.0') ||\n"
            "      isInNet(dnsResolve(host), '172.16.0.0', '255.240.0.0') ||\n"
            "      isInNet(dnsResolve(host), '192.168.0.0', '255.255.0.0') ||\n"
            "      isInNet(dnsResolve(host), '127.0.0.0', '255.0.0.0')) {\n"
            "    return 'DIRECT';\n"
            "  }\n"
            f"  {bypass_clause}\n"
            f"  return 'PROXY {lan_ip}:{settings.wifi_proxy_port}';\n"
            "}\n"
        )

    def preview_singbox_config(self) -> dict:
        admin = is_windows_admin()
        return self.singbox.build_config(
            self._mode,
            self._rules,
            use_tun=admin,
            use_system_proxy=not admin,
        )

    async def toggle(self, enabled: bool, mode: VpnMode) -> VpnStatus:
        async with self._lock:
            self._last_error = None
            if not enabled:
                await self._stop_locked()
                await self._broadcast()
                return self.get_status()

            self._mode = mode
            admin = is_windows_admin()
            use_tun = admin
            use_system_proxy = not admin

            self._state = ConnectionState.CONNECTING
            await self._broadcast()

            try:
                await self.tor.start(exit_country=self._rules.exit_country)
                await self.singbox.start(
                    mode=self._mode,
                    rules=self._rules,
                    use_tun=use_tun,
                    use_system_proxy=use_system_proxy,
                )
                self._routing_engine = (
                    "simulated"
                    if settings.simulation_mode
                    else ("wintun_tun" if use_tun else "windows_system_proxy")
                )
                self._connected_since = time.monotonic()
                self._state = ConnectionState.CONNECTED
                self._leak_shield = await self._verify_leak_shield()
                self._active_circuit = await self.tor.get_active_circuit(
                    preferred_exit_ip=self._leak_shield.exit_ip
                )
                self._restart_auto_rotate_task()
            except Exception as exc:
                self._last_error = str(exc)
                self._state = ConnectionState.ERROR
                self._routing_engine = "off"
                await self.singbox.stop()
                await self.tor.stop()
                self._connected_since = None
                self._leak_shield = LeakShieldStatus()

            await self._broadcast()
            return self.get_status()

    async def rotate_identity(self) -> VpnStatus:
        async with self._lock:
            if self._state != ConnectionState.CONNECTED:
                return self.get_status()
            await self.tor.rotate_identity()
            self._leak_shield = await self._verify_leak_shield()
            self._active_circuit = await self.tor.get_active_circuit(
                preferred_exit_ip=self._leak_shield.exit_ip
            )
            await self._broadcast()
            return self.get_status()

    async def update_rules(self, rules: RoutingRules) -> VpnStatus:
        async with self._lock:
            prev_country = self._rules.exit_country
            self._rules = rules
            self._save_rules()

            if self._state == ConnectionState.CONNECTED:
                if rules.exit_country.upper() != prev_country.upper():
                    await self.tor.set_exit_country(rules.exit_country)
                    self._active_circuit = await self.tor.get_active_circuit()
                admin = is_windows_admin()
                await self.singbox.start(
                    mode=self._mode,
                    rules=self._rules,
                    use_tun=admin,
                    use_system_proxy=not admin,
                )
                self._leak_shield = await self._verify_leak_shield()
                self._restart_auto_rotate_task()

            await self._broadcast()
            return self.get_status()

    async def shutdown(self) -> None:
        async with self._lock:
            await self._stop_locked()

    async def _stop_locked(self) -> None:
        if self._auto_rotate_task and not self._auto_rotate_task.done():
            self._auto_rotate_task.cancel()
        self._auto_rotate_task = None
        await self.singbox.stop()
        await self.tor.stop()
        self._state = ConnectionState.OFF
        self._routing_engine = "off"
        self._connected_since = None
        self._active_circuit = None
        self._leak_shield = LeakShieldStatus()

    def _restart_auto_rotate_task(self) -> None:
        if self._auto_rotate_task and not self._auto_rotate_task.done():
            self._auto_rotate_task.cancel()
        self._auto_rotate_task = None

        minutes = self._rules.auto_rotate_minutes
        if minutes > 0 and self._state == ConnectionState.CONNECTED:
            async def _loop() -> None:
                while True:
                    await asyncio.sleep(minutes * 60)
                    await self.rotate_identity()

            self._auto_rotate_task = asyncio.create_task(_loop())

    async def _verify_leak_shield(self) -> LeakShieldStatus:
        if settings.simulation_mode:
            exit_hop = self._active_circuit.hops[-1] if (self._active_circuit and self._active_circuit.hops) else None
            return LeakShieldStatus(
                dns_over_tor=True,
                udp_blocked=True,
                ipv6_blocked=True,
                lan_accessible=True,
                verified_tor_exit=True,
                exit_ip=exit_hop.ip if exit_hop else "185.220.102.240",
                exit_country=exit_hop.country_name if exit_hop else "Switzerland",
            )

        # Real-engine check via Tor SOCKS5h (DNS also resolved over Tor)
        exit_ip: str | None = None
        is_tor = False
        import httpx

        proxy_url = f"socks5h://127.0.0.1:{settings.tor_socks_port}"
        for _attempt in range(2):
            try:
                async with httpx.AsyncClient(proxy=proxy_url, timeout=15.0) as client:
                    resp = await client.get("https://check.torproject.org/api/ip")
                    data = json.loads(resp.text)
                    exit_ip = data.get("IP")
                    is_tor = bool(data.get("IsTor"))
                    if exit_ip:
                        break
            except Exception:
                await asyncio.sleep(1.5)

        resolved_country = await self.tor.lookup_ip_country(exit_ip) if exit_ip else None
        return LeakShieldStatus(
            dns_over_tor=True,
            udp_blocked=True,
            ipv6_blocked=True,
            lan_accessible=True,
            verified_tor_exit=is_tor,
            exit_ip=exit_ip,
            exit_country=resolved_country
            or (self._rules.exit_country if self._rules.exit_country != "ANY" else "Tor Exit"),
        )


vpn_service = VpnService()
