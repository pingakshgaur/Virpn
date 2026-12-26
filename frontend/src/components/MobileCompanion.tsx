import { useEffect, useState } from "react";
import { Check, Copy } from "lucide-react";
import { api } from "../api/client";
import type { MobileSyncInfo, QrResponse } from "../types/vpn";

interface MobileCompanionProps {
  wifiGatewayActive: boolean;
  onNotify: (message: string) => void;
}

export function MobileCompanion({ wifiGatewayActive, onNotify }: MobileCompanionProps) {
  const [info, setInfo] = useState<MobileSyncInfo | null>(null);
  const [qrTarget, setQrTarget] = useState<"dashboard" | "pac">("dashboard");
  const [qr, setQr] = useState<QrResponse | null>(null);
  const [copiedKey, setCopiedKey] = useState<string | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);

  useEffect(() => {
    setLoadError(null);
    api
      .getMobileSync()
      .then(setInfo)
      .catch((err: Error) => setLoadError(err.message));
  }, [wifiGatewayActive]);

  useEffect(() => {
    api
      .getMobileQr(qrTarget)
      .then(setQr)
      .catch((err: Error) => setLoadError(err.message));
  }, [qrTarget]);

  const copyText = (val: string, key: string, label: string) => {
    navigator.clipboard.writeText(val).then(() => {
      setCopiedKey(key);
      onNotify(`Copied ${label}`);
      window.setTimeout(() => setCopiedKey(null), 1600);
    });
  };

  return (
    <div className="stack morph-in">
      {loadError && <div className="error-banner mono">Mobile sync unavailable: {loadError}</div>}

      <div className="two-col-grid">
        <section className="module">
          <div className="module-label">
            <span>01 / Phone ↔ Laptop Wi-Fi Hub</span>
            <span className="mono">{wifiGatewayActive ? "HUB LIVE · v1" : "STANDBY"}</span>
          </div>

          <div className="phone-layout">
            {qr?.qr_data_uri && (
              <img src={qr.qr_data_uri} alt="Virpn Hub QR Code" className="qr-frame" />
            )}

            <div className="phone-details">
              <div className="chip-grid" style={{ marginBottom: 12 }}>
                <button
                  type="button"
                  className={`chip ${qrTarget === "dashboard" ? "active" : ""}`}
                  onClick={() => setQrTarget("dashboard")}
                >
                  Hub / Dashboard URL
                </button>
                <button
                  type="button"
                  className={`chip ${qrTarget === "pac" ? "active" : ""}`}
                  onClick={() => setQrTarget("pac")}
                >
                  Manual Wi-Fi PAC
                </button>
              </div>

              {info && (
                <div className="code-block mono" style={{ marginBottom: 12 }}>
                  <div className="pac-row">
                    <span className="pac-url">
                      {info.wifi_proxy_host}:{info.wifi_proxy_port}
                    </span>
                    <button
                      type="button"
                      className="btn"
                      onClick={() =>
                        copyText(info.wifi_proxy_host, "ip", `Laptop IP ${info.wifi_proxy_host}`)
                      }
                    >
                      {copiedKey === "ip" ? <Check size={13} /> : <Copy size={13} />}
                      {copiedKey === "ip" ? "Copied" : "Copy IP"}
                    </button>
                  </div>
                  <div className="pac-sub">
                    API: {info.dashboard_url} · PAC: {info.pac_url}
                  </div>
                </div>
              )}

              <p className="body-copy">
                Switch Laptop Virpn to <strong>Wi-Fi Hub</strong>, then open the{" "}
                <strong>Virpn Android App</strong> → <strong>Hub</strong> tab → enter{" "}
                <span className="mono">{info?.wifi_proxy_host ?? "Laptop IP"}</span> and tap{" "}
                <strong>Connect Phone via PC Hub</strong>. All phone apps &amp; browsers tunnel
                through this laptop&apos;s Tor circuit automatically across all Virpn versions.
              </p>
            </div>
          </div>
        </section>

        <section className="module">
          <div className="module-label">
            <span>02 / Cross-Version &amp; Standalone Android</span>
            <span className="mono">PROTOCOL v1</span>
          </div>

          <p className="body-copy" style={{ marginBottom: 12 }}>
            <strong>At Home (Shared Wi-Fi Hub):</strong> Tunnel your Android phone directly through
            your laptop&apos;s Tor engine with zero Tor battery drain on the phone. Both devices
            share the live Tor circuit simultaneously.
          </p>
          <p className="body-copy">
            <strong>Away From Home (5G / Public Wi-Fi):</strong> Simply flip the Master Switch
            inside the Virpn Android App (or tap the Quick Settings tile) to run Virpn&apos;s
            built-in on-device 3-hop Tor engine independently—no laptop needed.
          </p>
        </section>
      </div>
    </div>
  );
}
