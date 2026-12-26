import { Power } from "lucide-react";
import type { ConnectionState, RoutingEngine, VpnMode } from "../types/vpn";

interface PowerSwitchProps {
  state: ConnectionState;
  mode: VpnMode;
  selectedMode: VpnMode;
  routingEngine: RoutingEngine;
  uptimeSeconds: number;
  bootstrapProgress: number;
  busy: boolean;
  onSelectMode: (mode: VpnMode) => void;
  onToggle: () => void;
}

const MODES: { id: VpnMode; label: string; sub: string }[] = [
  { id: "full_onion", label: "Full Onion", sub: "Wrap all traffic in Tor" },
  { id: "split_onion", label: "Split", sub: "Exclude trusted apps/sites" },
  { id: "wifi_gateway", label: "Wi-Fi Hub", sub: "Tunnel laptop + phones" },
];

function formatUptime(sec: number): string {
  const hrs = Math.floor(sec / 3600);
  const mins = Math.floor((sec % 3600) / 60);
  const rem = sec % 60;
  return [hrs, mins, rem].map((v) => String(v).padStart(2, "0")).join(":");
}

function engineLabel(engine: RoutingEngine): string {
  switch (engine) {
    case "wintun_tun":
      return "WINTUN TUN";
    case "windows_system_proxy":
      return "SYS PROXY";
    case "simulated":
      return "SIMULATION";
    default:
      return "STANDBY";
  }
}

export function PowerSwitch({
  state,
  mode,
  selectedMode,
  routingEngine,
  uptimeSeconds,
  bootstrapProgress,
  busy,
  onSelectMode,
  onToggle,
}: PowerSwitchProps) {
  const isOn = state === "connected";
  const isConnecting = state === "connecting";
  const locked = busy || isConnecting;

  const headline = isOn ? "PROTECTED" : isConnecting ? "LINKING" : "EXPOSED";

  return (
    <section className={`module ${isOn ? "active-glow" : ""}`}>
      <div className="module-label">
        <span>01 / Master Switch</span>
        <span className="mono">{isOn ? formatUptime(uptimeSeconds) : engineLabel(routingEngine)}</span>
      </div>

      <div className="hero-top">
        <div className="hero-state-block">
          <h2 className="hero-state-title dot-font">{headline}</h2>
          <p className="hero-state-sub mono">
            {isOn
              ? `${engineLabel(routingEngine)} · 3-HOP ONION`
              : isConnecting
                ? `BOOTSTRAPPING TOR · ${bootstrapProgress}%`
                : "DIRECT ISP CONNECTION"}
          </p>
        </div>

        <button
          type="button"
          className={`rocker ${isOn ? "on" : ""}`}
          onClick={onToggle}
          disabled={locked}
          aria-pressed={isOn}
          aria-label={isOn ? "Turn Virpn Off" : "Turn Virpn On"}
        >
          <span className="rocker-track-label left">ON</span>
          <span className="rocker-track-label right">OFF</span>
          <span className="rocker-knob">
            <Power size={24} strokeWidth={2.2} />
          </span>
        </button>
      </div>

      <div className="segment-row" role="radiogroup" aria-label="Routing mode">
        {MODES.map((item) => {
          const active = selectedMode === item.id;
          const isLive = isOn && mode === item.id;
          return (
            <button
              key={item.id}
              type="button"
              role="radio"
              aria-checked={active}
              className={`segment-btn ${active ? "active" : ""}`}
              onClick={() => onSelectMode(item.id)}
              disabled={locked}
            >
              <span className="segment-head">
                <span>{item.label}</span>
                <span className={`status-led sm ${isLive ? "on" : ""}`} />
              </span>
              <span className="segment-sub">{item.sub}</span>
            </button>
          );
        })}
      </div>
    </section>
  );
}
