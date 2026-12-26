import { useEffect, useState } from "react";
import { Plus, Terminal, X } from "lucide-react";
import { api } from "../api/client";
import type { RoutingRules } from "../types/vpn";

interface RulesPanelProps {
  rules: RoutingRules;
  saving: boolean;
  onSave: (rules: RoutingRules, toastLabel: string) => Promise<boolean>;
}

const COUNTRIES = [
  { code: "ANY", label: "AUTO" },
  { code: "CH", label: "CH · Switzerland" },
  { code: "NL", label: "NL · Netherlands" },
  { code: "DE", label: "DE · Germany" },
  { code: "SE", label: "SE · Sweden" },
  { code: "IS", label: "IS · Iceland" },
  { code: "US", label: "US · United States" },
  { code: "JP", label: "JP · Japan" },
];

const ROTATE_OPTIONS = [0, 5, 15, 30, 60];

export function RulesPanel({ rules, saving, onSave }: RulesPanelProps) {
  const [draft, setDraft] = useState<RoutingRules>(rules);
  const [newProc, setNewProc] = useState("");
  const [newDomain, setNewDomain] = useState("");
  const [showJson, setShowJson] = useState(false);
  const [singboxJson, setSingboxJson] = useState<Record<string, unknown> | null>(null);
  const [jsonError, setJsonError] = useState<string | null>(null);

  useEffect(() => {
    setDraft(rules);
  }, [rules]);

  const applyImmediate = async (next: RoutingRules, label: string) => {
    const previous = draft;
    setDraft(next);
    const ok = await onSave(next, label);
    if (!ok) {
      setDraft(previous);
    }
  };

  const addProcess = () => {
    const val = newProc.trim();
    if (!val || draft.bypass_processes.includes(val)) return;
    setNewProc("");
    void applyImmediate(
      { ...draft, bypass_processes: [...draft.bypass_processes, val] },
      `Added ${val} bypass`,
    );
  };

  const removeProcess = (proc: string) => {
    void applyImmediate(
      { ...draft, bypass_processes: draft.bypass_processes.filter((p) => p !== proc) },
      `Removed ${proc}`,
    );
  };

  const addDomain = () => {
    const val = newDomain.trim().replace(/^\.+/, "");
    if (!val || draft.bypass_domains.includes(val)) return;
    setNewDomain("");
    void applyImmediate(
      { ...draft, bypass_domains: [...draft.bypass_domains, val] },
      `Added .${val} bypass`,
    );
  };

  const removeDomain = (dom: string) => {
    void applyImmediate(
      { ...draft, bypass_domains: draft.bypass_domains.filter((d) => d !== dom) },
      `Removed .${dom}`,
    );
  };

  const toggleJson = async () => {
    if (showJson) {
      setShowJson(false);
      return;
    }
    setJsonError(null);
    try {
      const cfg = await api.getSingBoxPreview();
      setSingboxJson(cfg);
      setShowJson(true);
    } catch (err) {
      setJsonError(err instanceof Error ? err.message : "Failed to load sing-box config");
    }
  };

  return (
    <div className="two-col-grid morph-in">
      <div className="stack">
        <section className="module">
          <div className="module-label">
            <span>01 / Exit Country</span>
            <span className="mono">{saving ? "APPLYING..." : draft.exit_country}</span>
          </div>

          <div className="chip-grid">
            {COUNTRIES.map((c) => (
              <button
                key={c.code}
                type="button"
                className={`chip ${draft.exit_country === c.code ? "active" : ""}`}
                onClick={() =>
                  void applyImmediate(
                    { ...draft, exit_country: c.code },
                    `Exit country set to ${c.code}`,
                  )
                }
                disabled={saving}
              >
                {c.label}
              </button>
            ))}
          </div>
        </section>

        <section className="module">
          <div className="module-label">
            <span>02 / Auto-Rotate Identity</span>
            <span className="mono">
              {draft.auto_rotate_minutes === 0 ? "MANUAL" : `EVERY ${draft.auto_rotate_minutes}M`}
            </span>
          </div>

          <div className="chip-grid">
            {ROTATE_OPTIONS.map((mins) => (
              <button
                key={mins}
                type="button"
                className={`chip mono ${draft.auto_rotate_minutes === mins ? "active" : ""}`}
                onClick={() =>
                  void applyImmediate(
                    { ...draft, auto_rotate_minutes: mins },
                    mins === 0 ? "Auto-rotate disabled" : `Auto-rotate every ${mins}m`,
                  )
                }
                disabled={saving}
              >
                {mins === 0 ? "OFF" : `${mins}M`}
              </button>
            ))}
          </div>
        </section>

        <section className="module">
          <div className="module-label" style={{ marginBottom: showJson || jsonError ? 14 : 0 }}>
            <span>04 / Engine Diagnostics</span>
            <button type="button" className="btn" onClick={() => void toggleJson()}>
              <Terminal size={14} />
              {showJson ? "Hide Config" : "Inspect sing-box JSON"}
            </button>
          </div>

          {jsonError && <div className="error-banner mono">{jsonError}</div>}

          {showJson && singboxJson && (
            <pre className="code-block scroll mono">{JSON.stringify(singboxJson, null, 2)}</pre>
          )}
        </section>
      </div>

      <section className="module">
        <div className="module-label">
          <span>03 / Split Mode Exceptions</span>
          <span className="mono">DIRECT LANE</span>
        </div>

        <p className="body-copy" style={{ marginBottom: 14 }}>
          <strong>Why use Split Mode?</strong> Banking sites, video calls, streaming, and games
          often block Tor exit IPs or lag over 3 relays. Anything listed below uses your{" "}
          <strong>fast direct connection</strong> when Split mode is active, while all other
          browsing stays private behind Tor.
        </p>

        <div className="field-group">
          <div className="field-caption">
            Bypassed Windows Apps (active in Split + Admin Wintun TUN mode)
          </div>
          <div className="chip-grid">
            {draft.bypass_processes.map((proc) => (
              <button
                key={proc}
                type="button"
                className="chip mono"
                onClick={() => removeProcess(proc)}
                disabled={saving}
                title={`Remove ${proc} bypass`}
              >
                {proc}
                <X size={13} />
              </button>
            ))}
            {["steam.exe", "WhatsApp.exe", "Teams.exe"]
              .filter((p) => !draft.bypass_processes.includes(p))
              .map((preset) => (
                <button
                  key={preset}
                  type="button"
                  className="chip mono"
                  style={{ opacity: 0.72, borderStyle: "dashed" }}
                  onClick={() =>
                    void applyImmediate(
                      { ...draft, bypass_processes: [...draft.bypass_processes, preset] },
                      `Added ${preset} bypass`,
                    )
                  }
                  disabled={saving}
                  title={`Quick-add ${preset}`}
                >
                  <Plus size={12} />
                  {preset}
                </button>
              ))}
          </div>
          <div className="tag-input-row">
            <input
              type="text"
              className="text-input mono"
              placeholder="Add process e.g. valorant.exe"
              aria-label="Windows process name to bypass"
              value={newProc}
              onChange={(e) => setNewProc(e.target.value)}
              onKeyDown={(e) => e.key === "Enter" && addProcess()}
            />
            <button type="button" className="btn" onClick={addProcess} disabled={saving}>
              <Plus size={14} />
              Add
            </button>
          </div>
        </div>

        <div>
          <div className="field-caption">Bypassed Websites / Domain Suffixes</div>
          <div className="chip-grid">
            {draft.bypass_domains.map((dom) => (
              <button
                key={dom}
                type="button"
                className="chip mono"
                onClick={() => removeDomain(dom)}
                disabled={saving}
                title={`Remove .${dom} bypass`}
              >
                .{dom}
                <X size={13} />
              </button>
            ))}
            {["spotify.com", "zoom.us", "netflix.com", "hotstar.com"]
              .filter((d) => !draft.bypass_domains.includes(d))
              .map((preset) => (
                <button
                  key={preset}
                  type="button"
                  className="chip mono"
                  style={{ opacity: 0.72, borderStyle: "dashed" }}
                  onClick={() =>
                    void applyImmediate(
                      { ...draft, bypass_domains: [...draft.bypass_domains, preset] },
                      `Added .${preset} bypass`,
                    )
                  }
                  disabled={saving}
                  title={`Quick-add .${preset}`}
                >
                  <Plus size={12} />
                  {preset}
                </button>
              ))}
          </div>
          <div className="tag-input-row">
            <input
              type="text"
              className="text-input mono"
              placeholder="Add domain e.g. hdfcbank.com"
              aria-label="Domain suffix to bypass"
              value={newDomain}
              onChange={(e) => setNewDomain(e.target.value)}
              onKeyDown={(e) => e.key === "Enter" && addDomain()}
            />
            <button type="button" className="btn" onClick={addDomain} disabled={saving}>
              <Plus size={14} />
              Add
            </button>
          </div>
        </div>
      </section>
    </div>
  );
}
