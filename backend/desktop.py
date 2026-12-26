"""Virpn Native Windows Desktop Application entrypoint.

Launches:
  1. Embedded FastAPI + Uvicorn server on http://0.0.0.0:8787 (serves bundled React UI + API + /proxy.pac).
  2. Windows System Tray quick controller (Show Window, Toggle ON/OFF, Rotate IP, Clean Quit).
  3. Native Edge WebView2 Desktop Window (pywebview) — no browser chrome or console windows.
"""

from __future__ import annotations

import asyncio
import atexit
import os
import socket
import sys
import threading
import time
from pathlib import Path

# Ensure `app` package resolves cleanly both from source and when frozen by PyInstaller
_HERE = Path(__file__).resolve().parent
if str(_HERE) not in sys.path:
    sys.path.insert(0, str(_HERE))

import httpx
import pystray
import uvicorn
import webview
from PIL import Image, ImageDraw

from app.config import PROJECT_ROOT, settings
from app.engines.singbox_manager import clear_windows_system_proxy
from app.main import app as fastapi_app
from app.services.vpn_service import vpn_service

API_LOCAL_URL = f"http://127.0.0.1:{settings.api_port}"


def _port_open(port: int) -> bool:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.settimeout(0.25)
        return s.connect_ex(("127.0.0.1", port)) == 0


def _make_tray_icon(active: bool) -> Image.Image:
    size = 64
    candidates = [
        settings.frontend_dist_dir / "icon-192.png",
        PROJECT_ROOT / "frontend" / "public" / "icon-192.png",
        PROJECT_ROOT / "packaging" / "virpn-logo-master.png",
    ]
    img: Image.Image | None = None
    for path in candidates:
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
        draw.polygon([(14, 14), (24, 14), (32, 42), (40, 14), (50, 14), (36, 52), (28, 52)], fill=(244, 244, 241, 255))

    # Crisp corner status badge (emerald when protected, Nothing Red when exposed)
    draw = ImageDraw.Draw(img)
    badge_color = (45, 212, 150, 255) if active else (215, 25, 33, 255)
    draw.ellipse((42, 42, 62, 62), fill=(18, 18, 20, 255))
    draw.ellipse((45, 45, 59, 59), fill=badge_color)
    return img


class VirpnDesktopApp:
    def __init__(self) -> None:
        self._uvicorn_server: uvicorn.Server | None = None
        self._owns_server: bool = False
        self._window: webview.Window | None = None
        self._tray: pystray.Icon | None = None
        self._quitting: bool = False

    def start_backend(self) -> None:
        """Start embedded Uvicorn unless another Virpn instance is already listening."""
        if _port_open(settings.api_port):
            self._owns_server = False
            return

        self._owns_server = True
        # IMPORTANT: log_config=None avoids Uvicorn crashing when PyInstaller --noconsole sets stdout=None
        config = uvicorn.Config(
            fastapi_app,
            host=settings.api_host,
            port=settings.api_port,
            log_config=None,
            access_log=False,
        )
        self._uvicorn_server = uvicorn.Server(config)

        def _serve() -> None:
            assert self._uvicorn_server is not None
            self._uvicorn_server.run()

        thread = threading.Thread(target=_serve, name="virpn-uvicorn", daemon=True)
        thread.start()

        # Wait up to 8s for FastAPI to accept local connections
        deadline = time.monotonic() + 8.0
        while time.monotonic() < deadline:
            if _port_open(settings.api_port):
                return
            time.sleep(0.1)

    def _fetch_state(self) -> tuple[bool, str]:
        try:
            r = httpx.get(f"{API_LOCAL_URL}/api/vpn/status", timeout=1.5)
            data = r.json()
            return data.get("state") == "connected", data.get("mode", "full_onion")
        except Exception:
            return False, "full_onion"

    def start_tray(self) -> None:
        def on_show(_icon: pystray.Icon, _item: pystray.MenuItem) -> None:
            if self._window:
                self._window.show()
                try:
                    self._window.restore()
                except Exception:
                    pass

        def on_toggle(icon: pystray.Icon, _item: pystray.MenuItem) -> None:
            is_on, mode = self._fetch_state()
            try:
                httpx.post(
                    f"{API_LOCAL_URL}/api/vpn/toggle",
                    json={"enabled": not is_on, "mode": mode},
                    timeout=35.0,
                )
                now_on, _ = self._fetch_state()
                icon.icon = _make_tray_icon(now_on)
                icon.title = f"Virpn — {'PROTECTED' if now_on else 'EXPOSED'}"
            except Exception:
                pass

        def on_rotate(_icon: pystray.Icon, _item: pystray.MenuItem) -> None:
            try:
                httpx.post(f"{API_LOCAL_URL}/api/vpn/rotate", timeout=20.0)
            except Exception:
                pass

        def on_quit(_icon: pystray.Icon, _item: pystray.MenuItem) -> None:
            self.quit_app()

        menu = pystray.Menu(
            pystray.MenuItem("Open Virpn", on_show, default=True),
            pystray.MenuItem("Toggle ON / OFF", on_toggle),
            pystray.MenuItem("Rotate Exit IP", on_rotate),
            pystray.Menu.SEPARATOR,
            pystray.MenuItem("Quit Virpn", on_quit),
        )
        self._tray = pystray.Icon("Virpn", _make_tray_icon(False), "Virpn — Onion Switch", menu)
        threading.Thread(target=self._tray.run, name="virpn-tray", daemon=True).start()

    def shutdown_engines(self) -> None:
        if not self._owns_server:
            return
        try:
            if self._uvicorn_server:
                self._uvicorn_server.should_exit = True
        except Exception:
            pass
        try:
            asyncio.run(vpn_service.shutdown())
        except Exception:
            clear_windows_system_proxy()

    def quit_app(self) -> None:
        if self._quitting:
            return
        self._quitting = True
        if self._tray:
            try:
                self._tray.stop()
            except Exception:
                pass
        if self._window:
            try:
                self._window.destroy()
            except Exception:
                pass
        self.shutdown_engines()
        os._exit(0)

    def run(self) -> None:
        atexit.register(self.shutdown_engines)
        self.start_backend()
        self.start_tray()

        window = webview.create_window(
            title="Virpn — Onion Switch",
            url=f"{API_LOCAL_URL}/",
            width=1240,
            height=780,
            min_size=(840, 600),
            resizable=True,
            background_color="#f4f4f1",
        )
        self._window = window

        def on_closing() -> bool:
            # Close button cleanly shuts down Virpn (including Tor + Windows proxy restore)
            self.shutdown_engines()
            if self._tray:
                try:
                    self._tray.stop()
                except Exception:
                    pass
            return True

        window.events.closing += on_closing
        webview.start(gui="edgechromium", debug=False)


def main() -> None:
    # Support headless self-test flag (`Virpn.exe --check [out_file]`) for automated verification
    if "--check" in sys.argv:
        tray_ok = _make_tray_icon(False).size == (64, 64) and _make_tray_icon(True).size == (64, 64)
        report = (
            f"Virpn_CHECK ok={tray_ok} frozen={getattr(sys, 'frozen', False)} "
            f"tor={settings.tor_binary.is_file()} "
            f"sing_box={settings.singbox_binary.is_file()} "
            f"wintun={settings.wintun_dll.is_file()} "
            f"frontend={settings.frontend_dist_dir.is_dir()} "
            f"tray_icon={tray_ok} "
            f"runtime={settings.runtime_dir}"
        )
        idx = sys.argv.index("--check")
        if idx + 1 < len(sys.argv):
            Path(sys.argv[idx + 1]).write_text(report, encoding="utf-8")
        else:
            print(report)
        return

    VirpnDesktopApp().run()


if __name__ == "__main__":
    main()
