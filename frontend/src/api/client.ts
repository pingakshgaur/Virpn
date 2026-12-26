import { useEffect, useState } from "react";
import type { MobileSyncInfo, QrResponse, RoutingRules, VpnMode, VpnStatus } from "../types/vpn";

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await fetch(path, {
    headers: { "Content-Type": "application/json", ...(init?.headers ?? {}) },
    ...init,
  });
  if (!res.ok) {
    const detail = await res.text();
    throw new Error(detail || `HTTP ${res.status}`);
  }
  return (await res.json()) as T;
}

export const api = {
  getStatus: () => request<VpnStatus>("/api/vpn/status"),
  toggle: (enabled: boolean, mode: VpnMode) =>
    request<VpnStatus>("/api/vpn/toggle", {
      method: "POST",
      body: JSON.stringify({ enabled, mode }),
    }),
  rotateIdentity: () =>
    request<VpnStatus>("/api/vpn/rotate", { method: "POST" }),
  updateRules: (rules: RoutingRules) =>
    request<VpnStatus>("/api/vpn/rules", {
      method: "PUT",
      body: JSON.stringify(rules),
    }),
  getMobileSync: () => request<MobileSyncInfo>("/api/mobile/sync"),
  getMobileQr: (target: "dashboard" | "pac") =>
    request<QrResponse>(`/api/mobile/qr?target=${target}`),
  getSingBoxPreview: () => request<Record<string, unknown>>("/api/vpn/singbox-preview"),
};

/**
 * Subscribe to FastAPI's /ws/live WebSocket with automatic reconnect & REST fallback.
 */
export function useLiveVpnStatus() {
  const [status, setStatus] = useState<VpnStatus | null>(null);
  const [wsConnected, setWsConnected] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let active = true;
    let socket: WebSocket | null = null;
    let retryTimer: number | undefined;

    const connect = () => {
      const protocol = window.location.protocol === "https:" ? "wss:" : "ws:";
      const wsUrl = `${protocol}//${window.location.host}/ws/live`;
      socket = new WebSocket(wsUrl);

      socket.onopen = () => {
        if (!active) return;
        setWsConnected(true);
        setError(null);
      };

      socket.onmessage = (event) => {
        if (!active) return;
        try {
          const data = JSON.parse(event.data) as VpnStatus;
          setStatus(data);
        } catch {
          // Ignore malformed heartbeat frames
        }
      };

      socket.onerror = () => {
        if (!active) return;
        setWsConnected(false);
      };

      socket.onclose = () => {
        if (!active) return;
        setWsConnected(false);
        retryTimer = window.setTimeout(connect, 2000);
      };
    };

    api
      .getStatus()
      .then((initial) => {
        if (active) setStatus(initial);
      })
      .catch((err: Error) => {
        if (active) setError(err.message);
      });

    connect();

    return () => {
      active = false;
      if (retryTimer) window.clearTimeout(retryTimer);
      socket?.close();
    };
  }, []);

  return { status, setStatus, wsConnected, error };
}
