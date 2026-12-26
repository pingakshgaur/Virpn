"""Pydantic data models shared across REST API and WebSocket payloads."""

from __future__ import annotations

from enum import Enum
from typing import Literal
from pydantic import BaseModel, Field


class VpnMode(str, Enum):
    FULL_ONION = "full_onion"
    SPLIT_ONION = "split_onion"
    WIFI_GATEWAY = "wifi_gateway"


class ConnectionState(str, Enum):
    OFF = "off"
    CONNECTING = "connecting"
    CONNECTED = "connected"
    ERROR = "error"


class CircuitHop(BaseModel):
    role: Literal["guard", "middle", "exit"]
    nickname: str
    fingerprint: str
    ip: str
    country_code: str
    country_name: str


class CircuitInfo(BaseModel):
    circuit_id: str
    status: str
    hops: list[CircuitHop] = Field(default_factory=list)
    built_at: str | None = None


class LeakShieldStatus(BaseModel):
    dns_over_tor: bool = False
    udp_blocked: bool = False
    ipv6_blocked: bool = False
    lan_accessible: bool = True
    verified_tor_exit: bool = False
    exit_ip: str | None = None
    exit_country: str | None = None


class RoutingRules(BaseModel):
    exit_country: str = Field(
        default="ANY",
        description="Two-letter ISO country code (e.g., CH, NL, DE, US) or ANY.",
    )
    bypass_processes: list[str] = Field(
        default_factory=lambda: ["Spotify.exe", "Zoom.exe", "Discord.exe"]
    )
    bypass_domains: list[str] = Field(
        default_factory=lambda: ["local", "lan", "home.arpa"]
    )
    auto_rotate_minutes: int = Field(
        default=0,
        ge=0,
        le=120,
        description="0 disables automatic IP rotation.",
    )
    wifi_gateway_also_tunnels_laptop: bool = True


class ToggleRequest(BaseModel):
    enabled: bool
    mode: VpnMode = VpnMode.FULL_ONION


class VpnStatus(BaseModel):
    state: ConnectionState = ConnectionState.OFF
    mode: VpnMode = VpnMode.FULL_ONION
    simulation_mode: bool = True
    is_admin: bool = False
    routing_engine: str = "off"
    engines_detected: dict[str, bool] = Field(default_factory=dict)
    uptime_seconds: int = 0
    bootstrap_progress: int = 0
    last_error: str | None = None
    active_circuit: CircuitInfo | None = None
    leak_shield: LeakShieldStatus = Field(default_factory=LeakShieldStatus)
    rules: RoutingRules = Field(default_factory=RoutingRules)
    lan_ip: str = "127.0.0.1"
    wifi_proxy_address: str | None = None
    pac_url: str | None = None


class MobileSyncInfo(BaseModel):
    device_target: str = "Any Android 10–15 Phone (Virpn App)"
    dashboard_url: str
    pac_url: str
    wifi_proxy_host: str
    wifi_proxy_port: int
    wifi_gateway_active: bool
    singbox_mobile_profile: dict
    qr_payload_dashboard: str
    qr_payload_pac: str
