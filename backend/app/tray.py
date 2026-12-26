"""Optional Windows System Tray quick-switch for Virpn.

Run alongside the FastAPI backend to toggle Virpn ON/OFF, rotate your Onion IP,
or open the TypeScript Glass-Box dashboard straight from the Windows taskbar.
"""

from __future__ import annotations

from pathlib import Path
import webbrowser
import httpx
import pystray
from PIL import Image, ImageDraw

API_BASE = "http://127.0.0.1:8787"
DASHBOARD_URL = "http://127.0.0.1:5173"
_ROOT = Path(__file__).resolve().parents[2]


def _make_icon(active: bool) -> Image.Image:
    size = 64
    img: Image.Image | None = None
    for path in (
        _ROOT / "frontend" / "public" / "icon-192.png",
        _ROOT / "packaging" / "virpn-logo-master.png",
    ):
        if path.is_file():
            try:
                img = Image.open(path).convert("RGBA").resize((size, size), Image.Resampling.LANCZOS)
                break
            except Exception:
                img = None
    if img is None:
        img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        draw = ImageDraw.Draw(img)
        draw.rounded_rectangle((2, 2, 62, 62), radius=14, fill=(18, 18, 20, 255))
    draw = ImageDraw.Draw(img)
    badge = (45, 212, 150, 255) if active else (215, 25, 33, 255)
    draw.ellipse((42, 42, 62, 62), fill=(18, 18, 20, 255))
    draw.ellipse((45, 45, 59, 59), fill=badge)
    return img


def _fetch_state() -> tuple[bool, str]:
    try:
        resp = httpx.get(f"{API_BASE}/api/vpn/status", timeout=2.0)
        data = resp.json()
        return data.get("state") == "connected", data.get("mode", "full_onion")
    except Exception:
        return False, "full_onion"


def run_tray() -> None:
    def on_toggle(icon: pystray.Icon, _item: pystray.MenuItem) -> None:
        is_on, mode = _fetch_state()
        try:
            httpx.post(
                f"{API_BASE}/api/vpn/toggle",
                json={"enabled": not is_on, "mode": mode},
                timeout=15.0,
            )
            new_on, _ = _fetch_state()
            icon.icon = _make_icon(new_on)
            icon.title = f"Virpn — {'ON' if new_on else 'OFF'}"
        except Exception:
            pass

    def on_rotate(_icon: pystray.Icon, _item: pystray.MenuItem) -> None:
        try:
            httpx.post(f"{API_BASE}/api/vpn/rotate", timeout=10.0)
        except Exception:
            pass

    def on_open(_icon: pystray.Icon, _item: pystray.MenuItem) -> None:
        webbrowser.open(DASHBOARD_URL)

    def on_quit(icon: pystray.Icon, _item: pystray.MenuItem) -> None:
        icon.stop()

    is_on, _ = _fetch_state()
    menu = pystray.Menu(
        pystray.MenuItem("Toggle Virpn ON / OFF", on_toggle, default=True),
        pystray.MenuItem("Rotate Exit IP", on_rotate),
        pystray.MenuItem("Open Dashboard", on_open),
        pystray.Menu.SEPARATOR,
        pystray.MenuItem("Quit Tray", on_quit),
    )
    tray = pystray.Icon("Virpn", _make_icon(is_on), "Virpn", menu)
    tray.run()


if __name__ == "__main__":
    run_tray()
