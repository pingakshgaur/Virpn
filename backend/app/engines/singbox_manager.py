"""sing-box configuration builder & subprocess manager.

Supports two Windows traffic-capture layers automatically:
  1. Wintun Layer-3 TUN (when running as Administrator):
     Captures 100% of OS traffic (browsers, CLI tools, background apps) via Virpn-TUN.
  2. Windows System Proxy (when running as Standard User / non-Admin):
     Activates a local 127.0.0.1 mixed HTTP+SOCKS5 inbound with set_system_proxy=True so
     Chrome, Edge, Brave, and system apps immediately route through Tor with zero UAC prompt.
     Includes an explicit Win32 Registry + WinINet cleanup on stop() so internet is never
     left stuck on a dead proxy.
"""

from __future__ import annotations

import asyncio
import ctypes
import json
import os
import subprocess
from pathlib import Path
from typing import Any

from ..config import settings
from ..models import RoutingRules, VpnMode


def clear_windows_system_proxy() -> None:
    """Ensure Windows HKCU ProxyEnable is reset to 0 and notify browsers via WinINet."""
    if os.name != "nt":
        return
    try:
        import winreg

        key_path = r"Software\Microsoft\Windows\CurrentVersion\Internet Settings"
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, key_path, 0, winreg.KEY_SET_VALUE) as key:
            winreg.SetValueEx(key, "ProxyEnable", 0, winreg.REG_DWORD, 0)

        # Notify WinINet / Chromium / Edge that proxy settings changed immediately
        wininet = ctypes.windll.wininet
        INTERNET_OPTION_SETTINGS_CHANGED = 39
        INTERNET_OPTION_REFRESH = 37
        wininet.InternetSetOptionW(0, INTERNET_OPTION_SETTINGS_CHANGED, 0, 0)
        wininet.InternetSetOptionW(0, INTERNET_OPTION_REFRESH, 0, 0)
    except Exception:
        pass


class SingBoxManager:
    def __init__(self) -> None:
        self._proc: asyncio.subprocess.Process | None = None
        self._running: bool = False
        self._used_system_proxy: bool = False
        self._last_config_path: Path | None = None

    @property
    def is_running(self) -> bool:
        return self._running

    @property
    def last_config_path(self) -> Path | None:
        return self._last_config_path

    def build_config(
        self,
        mode: VpnMode,
        rules: RoutingRules,
        *,
        use_tun: bool = True,
        use_system_proxy: bool = False,
    ) -> dict[str, Any]:
        """Generate a sing-box v1.14+ configuration tailored to mode and privileges."""
        enable_tun = use_tun and (
            mode in (VpnMode.FULL_ONION, VpnMode.SPLIT_ONION)
            or (mode == VpnMode.WIFI_GATEWAY and rules.wifi_gateway_also_tunnels_laptop)
        )
        enable_sys_proxy = use_system_proxy and not enable_tun
        enable_wifi_proxy = mode == VpnMode.WIFI_GATEWAY

        inbounds: list[dict[str, Any]] = []

        if enable_tun:
            inbounds.append(
                {
                    "type": "tun",
                    "tag": "tun-in",
                    "interface_name": "Virpn-TUN",
                    "address": ["172.19.0.1/30"],
                    "mtu": 1400,
                    "auto_route": True,
                    "strict_route": True,
                    "stack": "system",
                }
            )

        if enable_sys_proxy:
            inbounds.append(
                {
                    "type": "mixed",
                    "tag": "system-proxy-in",
                    "listen": "127.0.0.1",
                    "listen_port": settings.local_proxy_port,
                    "set_system_proxy": True,
                }
            )

        if enable_wifi_proxy:
            inbounds.append(
                {
                    "type": "mixed",
                    "tag": "wifi-gateway-in",
                    "listen": "0.0.0.0",
                    "listen_port": settings.wifi_proxy_port,
                    "set_system_proxy": False,
                }
            )

        route_rules: list[dict[str, Any]] = [
            {"action": "sniff"},
            {"protocol": "dns", "action": "hijack-dns"},
            # Always keep private LAN & localhost direct so dashboard & router stay reachable
            {"ip_is_private": True, "outbound": "direct"},
            {"process_name": ["tor.exe"], "outbound": "direct"},
        ]

        # Split-Onion bypass rules (Daily Driver mode)
        if mode == VpnMode.SPLIT_ONION:
            if rules.bypass_processes:
                route_rules.append(
                    {
                        "process_name": rules.bypass_processes,
                        "outbound": "direct",
                    }
                )
            if rules.bypass_domains:
                route_rules.append(
                    {
                        "domain_suffix": rules.bypass_domains,
                        "outbound": "direct",
                    }
                )

        # Leak Shield: Tor only transports TCP. Reject non-DNS UDP & IPv6 to prevent real-IP leaks.
        route_rules.extend(
            [
                {"network": "udp", "action": "reject"},
                {"ip_cidr": ["::/0"], "action": "reject"},
            ]
        )

        return {
            "log": {"level": "info", "timestamp": True},
            "dns": {
                "servers": [
                    {
                        "tag": "tor-dns",
                        "type": "udp",
                        "server": "127.0.0.1",
                        "server_port": settings.tor_dns_port,
                    }
                ],
                "strategy": "ipv4_only",
                "final": "tor-dns",
            },
            "inbounds": inbounds,
            "outbounds": [
                {
                    "type": "socks",
                    "tag": "tor-out",
                    "server": "127.0.0.1",
                    "server_port": settings.tor_socks_port,
                    "version": "5",
                },
                {"type": "direct", "tag": "direct"},
            ],
            "route": {
                "auto_detect_interface": True,
                "default_domain_resolver": "tor-dns",
                "rules": route_rules,
                "final": "tor-out",
            },
        }

    def write_config(
        self,
        mode: VpnMode,
        rules: RoutingRules,
        *,
        use_tun: bool = True,
        use_system_proxy: bool = False,
    ) -> Path:
        settings.runtime_dir.mkdir(parents=True, exist_ok=True)
        config_path = settings.runtime_dir / "sing-box.json"
        config_data = self.build_config(
            mode,
            rules,
            use_tun=use_tun,
            use_system_proxy=use_system_proxy,
        )
        config_path.write_text(json.dumps(config_data, indent=2), encoding="utf-8")
        self._last_config_path = config_path
        return config_path

    async def start(
        self,
        mode: VpnMode,
        rules: RoutingRules,
        *,
        use_tun: bool = True,
        use_system_proxy: bool = False,
    ) -> Path:
        config_path = self.write_config(
            mode,
            rules,
            use_tun=use_tun,
            use_system_proxy=use_system_proxy,
        )

        if settings.simulation_mode:
            self._running = True
            return config_path

        await self.stop()
        self._used_system_proxy = use_system_proxy and not use_tun
        creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0) if os.name == "nt" else 0
        self._proc = await asyncio.create_subprocess_exec(
            str(settings.singbox_binary),
            "run",
            "-c",
            str(config_path),
            cwd=str(settings.singbox_binary.parent),
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
            creationflags=creationflags,
        )
        self._running = True
        await asyncio.sleep(0.6)
        if self._proc.returncode is not None:
            out = (await self._proc.stdout.read()).decode(errors="ignore") if self._proc.stdout else ""
            err = (await self._proc.stderr.read()).decode(errors="ignore") if self._proc.stderr else ""
            self._running = False
            if self._used_system_proxy:
                clear_windows_system_proxy()
                self._used_system_proxy = False
            raise RuntimeError(f"sing-box.exe exited immediately: {(err or out)[-400:]}")
        return config_path

    async def stop(self) -> None:
        self._running = False
        if self._proc and self._proc.returncode is None:
            self._proc.terminate()
            try:
                await asyncio.wait_for(self._proc.wait(), timeout=5.0)
            except asyncio.TimeoutError:
                self._proc.kill()
        self._proc = None
        if self._used_system_proxy:
            clear_windows_system_proxy()
            self._used_system_proxy = False
