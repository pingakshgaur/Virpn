"""FastAPI REST API & WebSocket server for Virpn."""

from __future__ import annotations

import asyncio
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import Depends, FastAPI, Header, HTTPException, WebSocket, WebSocketDisconnect
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import PlainTextResponse
from fastapi.staticfiles import StaticFiles

from .config import settings
from .models import MobileSyncInfo, RoutingRules, ToggleRequest, VpnMode, VpnStatus
from .services.mobile_sync import generate_qr_data_uri
from .services.vpn_service import vpn_service


@asynccontextmanager
async def lifespan(_app: FastAPI):
    yield
    await vpn_service.shutdown()


app = FastAPI(
    title="Virpn API",
    version="0.4.0",
    description="Virpn — Personal Smart Onion VPN (Tor + sing-box + Universal Android Hub)",
    lifespan=lifespan,
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)


def verify_pin(x_virpn_pin: str | None = Header(default=None)) -> None:
    """Optional PIN guard for LAN mutating calls when VIRPN_ACCESS_PIN is set."""
    if settings.access_pin and x_virpn_pin != settings.access_pin:
        raise HTTPException(status_code=401, detail="Invalid or missing X-Virpn-Pin header.")


@app.get("/api/health")
async def health() -> dict:
    return {
        "ok": True,
        "app_version": "0.4.0",
        "protocol_version": 1,
        "simulation_mode": settings.simulation_mode,
        "engines_detected": {
            "tor": settings.tor_binary.is_file(),
            "sing_box": settings.singbox_binary.is_file(),
        },
    }


@app.get("/api/virpn/link")
async def virpn_link() -> dict:
    """Version-resilient handshake endpoint for cross-version PC <-> Phone Virpn linking."""
    return vpn_service.get_virpn_link_info()


@app.post("/api/virpn/enable-hub", response_model=VpnStatus, dependencies=[Depends(verify_pin)])
async def enable_wifi_hub() -> VpnStatus:
    """Remotely enable Laptop Wi-Fi Hub mode in 1 tap from any Virpn Android client."""
    return await vpn_service.toggle(enabled=True, mode=VpnMode.WIFI_GATEWAY)


@app.get("/api/vpn/status", response_model=VpnStatus)
async def get_status() -> VpnStatus:
    return vpn_service.get_status()


@app.post("/api/vpn/toggle", response_model=VpnStatus, dependencies=[Depends(verify_pin)])
async def toggle_vpn(body: ToggleRequest) -> VpnStatus:
    return await vpn_service.toggle(enabled=body.enabled, mode=body.mode)


@app.post("/api/vpn/rotate", response_model=VpnStatus, dependencies=[Depends(verify_pin)])
async def rotate_identity() -> VpnStatus:
    return await vpn_service.rotate_identity()


@app.put("/api/vpn/rules", response_model=VpnStatus, dependencies=[Depends(verify_pin)])
async def update_rules(rules: RoutingRules) -> VpnStatus:
    return await vpn_service.update_rules(rules)


@app.get("/api/vpn/singbox-preview")
async def singbox_preview() -> dict:
    """Inspect the exact leak-proof sing-box JSON generated for the current mode & rules."""
    return vpn_service.preview_singbox_config()


@app.get("/api/mobile/sync", response_model=MobileSyncInfo)
async def mobile_sync() -> MobileSyncInfo:
    return vpn_service.get_mobile_sync()


@app.get("/api/mobile/qr")
async def mobile_qr(target: str = "dashboard") -> dict:
    info = vpn_service.get_mobile_sync()
    payload = info.qr_payload_pac if target == "pac" else info.qr_payload_dashboard
    return {
        "target": target,
        "payload": payload,
        "qr_data_uri": generate_qr_data_uri(payload),
    }


@app.get("/proxy.pac", response_class=PlainTextResponse)
async def proxy_pac() -> PlainTextResponse:
    """Serve Proxy Auto-Config script for OxygenOS 15 Wi-Fi Gateway mode."""
    return PlainTextResponse(
        content=vpn_service.generate_pac_script(),
        media_type="application/x-ns-proxy-autoconfig",
    )


@app.websocket("/ws/live")
async def ws_live(websocket: WebSocket) -> None:
    await websocket.accept()
    queue: asyncio.Queue[VpnStatus] = asyncio.Queue(maxsize=16)

    async def on_status(status: VpnStatus) -> None:
        if queue.full():
            try:
                queue.get_nowait()
            except asyncio.QueueEmpty:
                pass
        await queue.put(status)

    vpn_service.subscribe(on_status)
    try:
        # Push initial snapshot immediately
        await websocket.send_json(vpn_service.get_status().model_dump(mode="json"))

        async def _heartbeat_and_push() -> None:
            while True:
                try:
                    status = await asyncio.wait_for(queue.get(), timeout=2.0)
                except asyncio.TimeoutError:
                    status = vpn_service.get_status()
                await websocket.send_json(status.model_dump(mode="json"))

        async def _recv_keepalive() -> None:
            while True:
                await websocket.receive_text()

        push_task = asyncio.create_task(_heartbeat_and_push())
        recv_task = asyncio.create_task(_recv_keepalive())
        done, pending = await asyncio.wait(
            {push_task, recv_task}, return_when=asyncio.FIRST_COMPLETED
        )
        for task in pending:
            task.cancel()
        for task in done:
            task.result()
    except WebSocketDisconnect:
        pass
    finally:
        vpn_service.unsubscribe(on_status)


# Serve built TypeScript frontend when present (standalone Virpn.exe & production LAN PWA)
if settings.frontend_dist_dir.is_dir():
    app.mount("/", StaticFiles(directory=str(settings.frontend_dist_dir), html=True), name="frontend")
