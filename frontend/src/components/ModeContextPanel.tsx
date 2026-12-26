import { useEffect, useState } from "react";
import { Check, Copy, Plus, X } from "lucide-react";
import { api } from "../api/client";
import type { MobileSyncInfo, QrResponse, RoutingRules, VpnMode } from "../types/vpn";

interface ModeContextPanelProps {
  selectedMode: VpnMode;
  connected: boolean;
  rules: RoutingRules;
  saving: boolean;
  onSaveRules: (rules: RoutingRules, toastLabel: string) => Promise<boolean>;
  onNotify: (message: string) => void;
}

const QUICK_COUNTRIES = [
  { code: "ANY", label: "AUTO" },
  { code: "CH", label: "CH" },
  { code: "NL", label: "NL" },
  { code: "DE", label: "DE" },
  { code: "SE", label: "SE" },
  { code: "IS", label: "IS" },
  { code: "US", label: "US" },
  { code: "JP", label: "JP" },
];

export function ModeContextPanel({
  selectedMode,
  connected,
  rules,
  saving,
  onSaveRules,
  onNotify,
}: ModeContextPanelProps) {
  const [quickDomain, setQuickDomain] = useState("");
  const [wifiInfo, setWifiInfo] = useState<MobileSyncInfo | null>(null);
  const [pacQr, setPacQr] = useState<QrResponse | null>(null);
  const [copied, setCopied] = useState(false);

  useEffect(() => {
    if (selectedMode !== "wifi_gateway") return;
    api.getMobileSync().then(setWifiInfo).catch(() => {});
    api.getMobileQr("pac").then(setPacQr).catch(() => {});
  }, [selectedMode, connected]);

  const addQuickDomain = () => {
    const clean = quickDomain.trim().replace(/^\.+/, "");
    if (!clean || rules.bypass_domains.includes(clean)) return;
    setQuickDomain("");
    void onSaveRules(
      { ...rules, bypass_domains: [...rules.bypass_domains, clean] },
      `Bypassed .${clean}`,
    );
  };

  const removeDomain = (dom: string) => {
    void onSaveRules(
      { ...rules, bypass_domains: rules.bypass_domains.filter((d) => d !== dom) },
      `Removed .${dom}`,
    );
  };

  const copyHost = () => {
    if (!wifiInfo) return;
    navigator.clipboard.writeText(wifiInfo.wifi_proxy_host).then(() => {
      setCopied(true);
      onNotify(`Copied Laptop IP ${wifiInfo.wifi_proxy_host}`);
      window.setTimeout(() => setCopied(false), 1600);
    });
  };

  const headerMeta =
    selectedMode === "full_onion"
      ? { title: "Mode / Full Onion Controls", tag: `EXIT · ${rules.exit_country}` }
      : selectedMode === "split_onion"
        ? {
            title: "Mode / Split Direct Lane",
            tag: `${rules.bypass_processes.length} APPS · ${rules.bypass_domains.length} DOMAINS`,
          }
        : {
            title: "Mode / Home Wi-Fi Gateway",
            tag: connected ? "LAN LIVE" : "READY ON LAN",
          };

  return (
    <section className="module">
      <div className="module-label">
        <span>{headerMeta.title}</span>
        <span className="mono">{headerMeta.tag}</span>
      </div>

      {/* Keyed by selectedMode so switching mode animates & swaps the interior cleanly */}
      <div key={selectedMode} className="context-swap">
        {selectedMode === "full_onion" && (
          <>
            <p className="body-copy">
              Every routed connection is wrapped across 3 Tor relays. Pick a preferred exit country
              for instant routing:
            </p>
            <div className="chip-grid">
              {QUICK_COUNTRIES.map((c) => (
                <button
                  key={c.code}
                  type="button"
                  className={`chip mono ${rules.exit_country === c.code ? "active" : ""}`}
                  disabled={saving}
                  onClick={() =>
                    void onSaveRules(
                      { ...rules, exit_country: c.code },
                      `Exit country set to ${c.code}`,
                    )
                  }
                >
                  {c.label}
                </button>
              ))}
            </div>
            <div className="field-caption mono" style={{ marginTop: "auto", marginBottom: 0 }}>
              AUTO-ROTATE: {rules.auto_rotate_minutes === 0 ? "MANUAL" : `EVERY ${rules.auto_rotate_minutes}M`}
            </div>
          </>
        )}

        {selectedMode === "split_onion" && (
          <>
            <p className="body-copy">
              Keep your browsing private via Tor while letting trusted sites &amp; apps (Banking,
              Zoom, Spotify, Games) use your normal fast connection so they don&apos;t get blocked:
            </p>
            <div className="chip-grid">
              {rules.bypass_domains.map((dom) => (
                <button
                  key={dom}
                  type="button"
                  className="chip mono"
                  disabled={saving}
                  onClick={() => removeDomain(dom)}
                  title={`Remove .${dom}`}
                >
                  .{dom}
                  <X size={12} />
                </button>
              ))}
              {["spotify.com", "zoom.us", "netflix.com"]
                .filter((d) => !rules.bypass_domains.includes(d))
                .map((preset) => (
                  <button
                    key={preset}
                    type="button"
                    className="chip mono"
                    style={{ opacity: 0.72, borderStyle: "dashed" }}
                    disabled={saving}
                    onClick={() =>
                      void onSaveRules(
                        { ...rules, bypass_domains: [...rules.bypass_domains, preset] },
                        `Bypassed .${preset}`,
                      )
                    }
                    title={`Quick-add .${preset} to Direct lane`}
                  >
                    <Plus size={12} />
                    {preset}
                  </button>
                ))}
            </div>
            <div className="tag-input-row" style={{ marginTop: "auto" }}>
              <input
                type="text"
                className="text-input mono"
                placeholder="Add site to bypass e.g. hdfc.com"
                aria-label="Quick bypass domain"
                value={quickDomain}
                onChange={(e) => setQuickDomain(e.target.value)}
                onKeyDown={(e) => e.key === "Enter" && addQuickDomain()}
              />
              <button type="button" className="btn" onClick={addQuickDomain} disabled={saving}>
                <Plus size={14} />
                Add
              </button>
            </div>
          </>
        )}

        {selectedMode === "wifi_gateway" && (
          <>
            <div className="context-qr-row">
              {pacQr?.qr_data_uri && (
                <img src={pacQr.qr_data_uri} alt="Wi-Fi Hub QR" className="qr-mini" />
              )}
              <div style={{ flex: 1, minWidth: 200 }}>
                <p className="body-copy" style={{ marginBottom: 10 }}>
                  Protects <strong>both this laptop and your phone</strong> on home Wi-Fi. Open{" "}
                  <strong>Virpn</strong> on your phone → <strong>Hub</strong> tab → enter this
                  Laptop IP and tap <strong>Connect Phone via PC Hub</strong>:
                </p>
                {wifiInfo && (
                  <div className="code-block mono">
                    <div className="pac-row">
                      <span className="pac-url">
                        {wifiInfo.wifi_proxy_host} (Port {wifiInfo.wifi_proxy_port})
                      </span>
                      <button type="button" className="btn" onClick={copyHost}>
                        {copied ? <Check size={13} /> : <Copy size={13} />}
                        {copied ? "Copied" : "Copy IP"}
                      </button>
                    </div>
                    <div className="pac-sub">PAC (other devices): {wifiInfo.pac_url}</div>
                  </div>
                )}
              </div>
            </div>
          </>
        )}
      </div>
    </section>
  );
}
