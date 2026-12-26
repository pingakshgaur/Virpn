"""Mobile companion profile & QR helper for OnePlus Nord CE3 Lite (OxygenOS 15)."""

from __future__ import annotations

import base64
import io
from typing import Any

from ..config import settings
from ..models import MobileSyncInfo, RoutingRules


def build_singbox_mobile_profile(rules: RoutingRules) -> dict[str, Any]:
    """Generate a sing-box Android (SFA) profile that chains into Orbot's local SOCKS5 port.

    This lets the OnePlus Nord CE3 Lite mirror Virpn's exact Split-Onion bypass rules
    even when away from home on 5G or public Wi-Fi.
    """
    route_rules: list[dict[str, Any]] = [
        {"action": "sniff"},
        {"protocol": "dns", "action": "hijack-dns"},
        {"ip_is_private": True, "outbound": "direct"},
    ]
    if rules.bypass_domains:
        route_rules.append({"domain_suffix": rules.bypass_domains, "outbound": "direct"})
    route_rules.extend(
        [
            {"network": "udp", "action": "reject"},
            {"ip_cidr": ["::/0"], "action": "reject"},
        ]
    )

    return {
        "log": {"level": "info"},
        "inbounds": [
            {
                "type": "tun",
                "tag": "tun-in",
                "address": ["172.19.0.1/30"],
                "auto_route": True,
                "strict_route": True,
                "exclude_package": ["org.torproject.android"],
            }
        ],
        "outbounds": [
            {
                "type": "socks",
                "tag": "orbot-tor-out",
                "server": "127.0.0.1",
                "server_port": 9050,
                "version": "5",
            },
            {"type": "direct", "tag": "direct"},
        ],
        "route": {
            "rules": route_rules,
            "final": "orbot-tor-out",
        },
    }


def build_mobile_sync_info(
    lan_ip: str,
    wifi_gateway_active: bool,
    rules: RoutingRules,
) -> MobileSyncInfo:
    dashboard_url = f"http://{lan_ip}:{settings.api_port}"
    pac_url = f"{dashboard_url}/proxy.pac"
    return MobileSyncInfo(
        dashboard_url=dashboard_url,
        pac_url=pac_url,
        wifi_proxy_host=lan_ip,
        wifi_proxy_port=settings.wifi_proxy_port,
        wifi_gateway_active=wifi_gateway_active,
        singbox_mobile_profile=build_singbox_mobile_profile(rules),
        qr_payload_dashboard=dashboard_url,
        qr_payload_pac=pac_url,
    )


def generate_qr_data_uri(payload: str) -> str | None:
    """Return a base64 PNG data URI if qrcode + pillow are installed."""
    try:
        import qrcode
    except ImportError:
        return None

    img = qrcode.make(payload)
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    encoded = base64.b64encode(buf.getvalue()).decode("ascii")
    return f"data:image/png;base64,{encoded}"
