"""Application configuration and engine binary paths.

Supports both source/dev execution and frozen PyInstaller Virpn.exe bundles:
  - Read-only bundled assets (engines/, frontend_dist/) resolve from sys._MEIPASS.
  - Writable runtime files (tor-data/, torrc, sing-box.json, rules.json) resolve to
    %LOCALAPPDATA%\\Virpn\\runtime when frozen so installs under Program Files work cleanly.
"""

from __future__ import annotations

import os
import sys
from pathlib import Path
from pydantic_settings import BaseSettings, SettingsConfigDict

IS_FROZEN = bool(getattr(sys, "frozen", False))

if IS_FROZEN:
    PROJECT_ROOT = Path(getattr(sys, "_MEIPASS", Path(sys.executable).resolve().parent))
    DEFAULT_RUNTIME_DIR = Path(os.environ.get("LOCALAPPDATA", str(Path.home()))) / "Virpn" / "runtime"
    DEFAULT_FRONTEND_DIST = PROJECT_ROOT / "frontend_dist"
else:
    PROJECT_ROOT = Path(__file__).resolve().parents[2]
    DEFAULT_RUNTIME_DIR = PROJECT_ROOT / "runtime"
    DEFAULT_FRONTEND_DIST = PROJECT_ROOT / "frontend" / "dist"


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_prefix="VIRPN_",
        env_file=PROJECT_ROOT / ".env",
        extra="ignore",
    )

    api_host: str = "0.0.0.0"
    api_port: int = 8787

    # Optional PIN to protect mutating endpoints when exposed on Home Wi-Fi.
    access_pin: str = ""

    # Paths to bundled official engine binaries.
    tor_binary: Path = PROJECT_ROOT / "engines" / "tor" / "tor.exe"
    singbox_binary: Path = PROJECT_ROOT / "engines" / "sing-box" / "sing-box.exe"
    wintun_dll: Path = PROJECT_ROOT / "engines" / "sing-box" / "wintun.dll"
    runtime_dir: Path = DEFAULT_RUNTIME_DIR
    frontend_dist_dir: Path = DEFAULT_FRONTEND_DIST

    # Local Tor ports
    tor_socks_port: int = 9050
    tor_dns_port: int = 9053
    tor_control_port: int = 9051

    # Home Wi-Fi Gateway proxy port (mixed HTTP + SOCKS5 served by sing-box)
    wifi_proxy_port: int = 10808
    # Local Windows System Proxy port (used automatically when non-Admin)
    local_proxy_port: int = 10809

    # Force simulation mode even if binaries exist (useful for UI/API testing)
    force_simulation: bool = False

    @property
    def engines_available(self) -> bool:
        return self.tor_binary.is_file() and self.singbox_binary.is_file()

    @property
    def simulation_mode(self) -> bool:
        return self.force_simulation or not self.engines_available


settings = Settings()
