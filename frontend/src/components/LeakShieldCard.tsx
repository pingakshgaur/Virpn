import { Check, Copy, RefreshCw } from "lucide-react";
import { useState } from "react";
import type { ConnectionState, LeakShieldStatus, RoutingEngine } from "../types/vpn";

interface LeakShieldCardProps {
  state: ConnectionState;
  routingEngine: RoutingEngine;
  shield: LeakShieldStatus;
  rotating: boolean;
  onRotate: () => void;
  onNotify: (message: string) => void;
}

export function LeakShieldCard({
  state,
  routingEngine,
  shield,
  rotating,
  onRotate,
  onNotify,
}: LeakShieldCardProps) {
  const [copiedIp, setCopiedIp] = useState(false);

  const connected = state === "connected";
  const connecting = state === "connecting";
  const fullOsTun = routingEngine === "wintun_tun" || routingEngine === "simulated";
  const proxyOnly = connected && routingEngine === "windows_system_proxy";

  const statusTag = connecting
    ? "VERIFYING..."
    : connected && shield.verified_tor_exit
      ? "TOR VERIFIED"
      : connected
        ? "VERIFYING..."
        : "UNMASKED";

  const checks: {
    label: string;
    state: "ok" | "warn" | "off";
    tag: string;
    title: string;
  }[] = [
    {
      label: "DNS · TOR",
      state: connected && shield.dns_over_tor ? "ok" : "off",
      tag: connected ? "ON" : "OFF",
      title: "DNS requests routed through Tor DNSPort",
    },
    {
      label: "UDP · DROP",
      state: !connected ? "off" : fullOsTun && shield.udp_blocked ? "ok" : "warn",
      tag: !connected ? "OFF" : fullOsTun ? "ON" : "TUN",
      title: fullOsTun
        ? "OS-level UDP packets dropped via Wintun TUN"
        : "Browser traffic uses TCP proxy; full OS UDP drop requires Admin Wintun TUN",
    },
    {
      label: "IPV6 · OFF",
      state: !connected ? "off" : fullOsTun && shield.ipv6_blocked ? "ok" : "warn",
      tag: !connected ? "OFF" : fullOsTun ? "ON" : "TUN",
      title: fullOsTun
        ? "OS-level IPv6 rejected via Wintun TUN"
        : "Proxy forces IPv4 via Tor; full OS IPv6 block requires Admin Wintun TUN",
    },
    {
      label: "LAN · OK",
      state: shield.lan_accessible ? "ok" : "off",
      tag: shield.lan_accessible ? "ON" : "OFF",
      title: "Private LAN devices (192.168.x.x) stay directly reachable",
    },
  ];

  const handleCopyIp = () => {
    if (!connected || !shield.exit_ip) return;
    navigator.clipboard.writeText(shield.exit_ip).then(() => {
      setCopiedIp(true);
      onNotify(`Copied exit IP ${shield.exit_ip}`);
      window.setTimeout(() => setCopiedIp(false), 1600);
    });
  };

  return (
    <section className="module">
      <div className="module-label">
        <span>02 / Public Identity & Shield</span>
        <span className="mono">{statusTag}</span>
      </div>

      <div className="identity-body">
        <div className="identity-row">
          <div>
            <button
              type="button"
              className="ip-copy-btn"
              onClick={handleCopyIp}
              disabled={!connected || !shield.exit_ip}
              title={connected && shield.exit_ip ? "Click to copy Exit IP" : undefined}
            >
              <span className="ip-readout mono">
                {connected && shield.exit_ip
                  ? shield.exit_ip
                  : connecting
                    ? "0.0.0.0"
                    : "— . — . — . —"}
              </span>
              {connected && shield.exit_ip && (
                copiedIp ? <Check size={15} /> : <Copy size={15} />
              )}
            </button>
            <div className="ip-meta mono">
              {connected
                ? `${(shield.exit_country || "TOR EXIT").toUpperCase()} · EXIT NODE`
                : connecting
                  ? "BUILDING 3-HOP CIRCUIT..."
                  : "ORIGINAL ISP IP VISIBLE"}
            </div>
          </div>

          <button
            type="button"
            className="btn solid"
            onClick={onRotate}
            disabled={!connected || rotating}
          >
            <RefreshCw size={14} className={rotating ? "spin" : ""} />
            {rotating ? "Rotating" : "Rotate IP"}
          </button>
        </div>

        <div className="shield-strip">
          {checks.map((item) => (
            <div key={item.label} className="shield-pill mono" title={item.title}>
              <span>{item.label}</span>
              <span className={`shield-status ${item.state}`}>
                <span>{item.tag}</span>
                <span className={`shield-dot ${item.state}`} />
              </span>
            </div>
          ))}
        </div>

        {proxyOnly && (
          <p className="shield-note">
            Proxy mode masks browsers & proxy-aware apps. Run{" "}
            <span className="mono">scripts\run-admin.ps1</span> for OS-wide Wintun TUN + hard UDP/IPv6 drop.
          </p>
        )}
      </div>
    </section>
  );
}
