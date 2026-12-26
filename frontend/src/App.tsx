import { useCallback, useEffect, useRef, useState } from "react";
import type { MouseEvent } from "react";
import { flushSync } from "react-dom";
import { Info, Moon, Power, SlidersHorizontal, Smartphone, Sun, X } from "lucide-react";
import { api, useLiveVpnStatus } from "./api/client";
import { CircuitVisualizer } from "./components/CircuitVisualizer";
import { LeakShieldCard } from "./components/LeakShieldCard";
import { MobileCompanion } from "./components/MobileCompanion";
import { ModeContextPanel } from "./components/ModeContextPanel";
import { PowerSwitch } from "./components/PowerSwitch";
import { RulesPanel } from "./components/RulesPanel";
import type { RoutingRules, VpnMode } from "./types/vpn";

type TabId = "control" | "routing" | "phone";
type Theme = "light" | "dark";

const TABS: TabId[] = ["control", "routing", "phone"];
const BOOTSTRAP_DOTS = Array.from({ length: 20 }, (_, i) => (i + 1) * 5);

export default function App() {
  const { status, setStatus, wsConnected, error } = useLiveVpnStatus();
  const [tab, setTab] = useState<TabId>("control");
  const [theme, setTheme] = useState<Theme>(() => {
    const saved = window.localStorage.getItem("virpn-theme");
    return saved === "dark" ? "dark" : "light";
  });
  const [selectedMode, setSelectedMode] = useState<VpnMode>("full_onion");
  const [busy, setBusy] = useState(false);
  const [rotating, setRotating] = useState(false);
  const [savingRules, setSavingRules] = useState(false);
  const [actionError, setActionError] = useState<string | null>(null);
  const [dismissedBackendErr, setDismissedBackendErr] = useState<string | null>(null);
  const [showEngineInfo, setShowEngineInfo] = useState(false);
  const [toast, setToast] = useState<string | null>(null);
  const [displayUptime, setDisplayUptime] = useState(0);
  const toastTimerRef = useRef<number | undefined>(undefined);
  const themeTimerRef = useRef<number | undefined>(undefined);

  const showToast = useCallback((message: string) => {
    setToast(message);
    if (toastTimerRef.current) window.clearTimeout(toastTimerRef.current);
    toastTimerRef.current = window.setTimeout(() => setToast(null), 2200);
  }, []);

  const applyThemeDom = useCallback((next: Theme) => {
    document.documentElement.setAttribute("data-theme", next);
    window.localStorage.setItem("virpn-theme", next);
    const metaTheme = document.querySelector('meta[name="theme-color"]');
    if (metaTheme) {
      metaTheme.setAttribute("content", next === "dark" ? "#09090a" : "#f4f4f1");
    }
  }, []);

  useEffect(() => {
    applyThemeDom(theme);
  }, [theme, applyThemeDom]);

  const handleToggleTheme = useCallback(
    (e: MouseEvent<HTMLButtonElement>) => {
      const next: Theme = theme === "light" ? "dark" : "light";
      const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
      const docWithVt = document as Document & {
        startViewTransition?: (cb: () => void) => { ready: Promise<void> };
      };

      const commit = () => {
        applyThemeDom(next);
        flushSync(() => setTheme(next));
      };

      if (reducedMotion) {
        commit();
        return;
      }

      if (typeof docWithVt.startViewTransition === "function") {
        const rect = e.currentTarget.getBoundingClientRect();
        const x = rect.left + rect.width / 2;
        const y = rect.top + rect.height / 2;
        const endRadius = Math.hypot(
          Math.max(x, window.innerWidth - x),
          Math.max(y, window.innerHeight - y),
        );
        const vt = docWithVt.startViewTransition(commit);
        vt.ready
          .then(() => {
            document.documentElement.animate(
              {
                clipPath: [
                  `circle(0px at ${x}px ${y}px)`,
                  `circle(${endRadius}px at ${x}px ${y}px)`,
                ],
              },
              {
                duration: 460,
                easing: "cubic-bezier(0.22, 1, 0.36, 1)",
                pseudoElement: "::view-transition-new(root)",
              },
            );
          })
          .catch(() => {});
        return;
      }

      // Synchronized surface crossfade fallback for browsers without View Transitions API
      document.documentElement.classList.add("theme-transitioning");
      commit();
      if (themeTimerRef.current) window.clearTimeout(themeTimerRef.current);
      themeTimerRef.current = window.setTimeout(() => {
        document.documentElement.classList.remove("theme-transitioning");
      }, 380);
    },
    [theme, applyThemeDom],
  );

  useEffect(() => {
    if (status?.mode) {
      setSelectedMode(status.mode);
    }
  }, [status?.mode]);

  useEffect(() => {
    if (status?.state !== "connected") {
      setDisplayUptime(0);
      return;
    }
    setDisplayUptime(status.uptime_seconds);
    const id = window.setInterval(() => {
      setDisplayUptime((prev) => prev + 1);
    }, 1000);
    return () => window.clearInterval(id);
  }, [status?.state, status?.uptime_seconds]);

  useEffect(() => {
    if (!showEngineInfo) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setShowEngineInfo(false);
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [showEngineInfo]);

  const handleToggle = async () => {
    if (!status) return;
    setBusy(true);
    setActionError(null);
    setDismissedBackendErr(null);
    try {
      const nextEnabled = status.state !== "connected";
      const updated = await api.toggle(nextEnabled, selectedMode);
      setStatus(updated);
      if (updated.state === "connected") {
        showToast("Virpn protected via 3-hop Tor");
      } else if (updated.state === "off") {
        showToast("Virpn disconnected · Direct internet restored");
      }
    } catch (err) {
      setActionError(err instanceof Error ? err.message : "Toggle failed");
    } finally {
      setBusy(false);
    }
  };

  const handleSelectMode = async (mode: VpnMode) => {
    setSelectedMode(mode);
    if (status?.state === "connected" && status.mode !== mode) {
      setBusy(true);
      setActionError(null);
      try {
        const updated = await api.toggle(true, mode);
        setStatus(updated);
        showToast(`Switched mode to ${mode.replace("_", " ").toUpperCase()}`);
      } catch (err) {
        setActionError(err instanceof Error ? err.message : "Mode switch failed");
      } finally {
        setBusy(false);
      }
    }
  };

  const handleRotate = async () => {
    setRotating(true);
    setActionError(null);
    try {
      const updated = await api.rotateIdentity();
      setStatus(updated);
      showToast(
        updated.leak_shield.exit_ip
          ? `New exit IP · ${updated.leak_shield.exit_ip}`
          : "Circuit rotated",
      );
    } catch (err) {
      setActionError(err instanceof Error ? err.message : "IP rotation failed");
    } finally {
      setRotating(false);
    }
  };

  const handleSaveRules = async (rules: RoutingRules, toastLabel: string): Promise<boolean> => {
    setSavingRules(true);
    setActionError(null);
    try {
      const updated = await api.updateRules(rules);
      setStatus(updated);
      showToast(toastLabel);
      return true;
    } catch (err) {
      setActionError(err instanceof Error ? err.message : "Failed to save rules");
      return false;
    } finally {
      setSavingRules(false);
    }
  };

  const isConnected = status?.state === "connected";
  const isConnecting = status?.state === "connecting";
  const ledClass = isConnected ? "on" : isConnecting ? "linking" : "";
  const activeTabIndex = TABS.indexOf(tab);

  const rawBackendErr = status?.last_error ?? null;
  const visibleError =
    actionError ||
    (rawBackendErr && rawBackendErr !== dismissedBackendErr ? rawBackendErr : null) ||
    (error ? `Backend unreachable: ${error}` : null);

  const engineBadgeText = !wsConnected
    ? "OFFLINE"
    : status?.simulation_mode
      ? "SIMULATION"
      : status?.is_admin
        ? "ADMIN · TUN"
        : "SYS PROXY";

  const progress = status?.bootstrap_progress ?? 0;

  return (
    <div className="shell">
      <header className="header">
        <div className="wordmark">
          <img
            src="/icon-192.png"
            alt=""
            className="wordmark-logo"
            width={28}
            height={28}
            aria-hidden="true"
          />
          <span className="wordmark-text dot-font">Virpn</span>
          <span className={`status-led ${ledClass}`} />
          <span className="wordmark-tag mono">ONION SWITCH</span>
        </div>

        <div className="nav-bar" role="tablist" aria-label="Virpn sections">
          <span
            className="nav-slider"
            style={{ transform: `translateX(${activeTabIndex * 100}%)` }}
            aria-hidden="true"
          />
          <button
            type="button"
            role="tab"
            id="tab-control"
            aria-selected={tab === "control"}
            aria-controls="panel-control"
            className={`nav-tab ${tab === "control" ? "active" : ""}`}
            onClick={() => setTab("control")}
          >
            <Power size={15} />
            Control
          </button>
          <button
            type="button"
            role="tab"
            id="tab-routing"
            aria-selected={tab === "routing"}
            aria-controls="panel-routing"
            className={`nav-tab ${tab === "routing" ? "active" : ""}`}
            onClick={() => setTab("routing")}
          >
            <SlidersHorizontal size={15} />
            Routing
          </button>
          <button
            type="button"
            role="tab"
            id="tab-phone"
            aria-selected={tab === "phone"}
            aria-controls="panel-phone"
            className={`nav-tab ${tab === "phone" ? "active" : ""}`}
            onClick={() => setTab("phone")}
          >
            <Smartphone size={15} />
            Phone
          </button>
        </div>

        <div className="header-controls">
          <button
            type="button"
            className={`pill-btn mono ${!wsConnected ? "warn" : isConnected ? "ok" : ""}`}
            onClick={() => setShowEngineInfo((v) => !v)}
            aria-expanded={showEngineInfo}
            title="Inspect active routing engine"
          >
            <Info size={13} />
            {engineBadgeText}
          </button>

          {showEngineInfo && (
            <div className="engine-popover" role="dialog" aria-label="Routing engine details">
              <div
                style={{
                  display: "flex",
                  justifyContent: "space-between",
                  alignItems: "center",
                  marginBottom: 6,
                }}
              >
                <strong className="mono">{engineBadgeText}</strong>
                <button
                  type="button"
                  className="banner-close"
                  style={{ color: "var(--ink)" }}
                  onClick={() => setShowEngineInfo(false)}
                  aria-label="Close engine info"
                >
                  <X size={14} />
                </button>
              </div>
              {status?.is_admin ? (
                <span>
                  Running with <strong>Administrator Wintun TUN</strong>. All OS TCP/DNS traffic
                  routes through Tor, and raw UDP + IPv6 are dropped at the adapter level.
                </span>
              ) : (
                <span>
                  Running in <strong>Windows System Proxy</strong> mode (no UAC needed). Chrome,
                  Edge, Brave, and proxy-aware apps route through Tor. Run{" "}
                  <span className="mono">scripts\run-admin.ps1</span> to upgrade to OS-wide Wintun
                  TUN.
                </span>
              )}
            </div>
          )}

          <button
            type="button"
            className="icon-btn"
            onClick={handleToggleTheme}
            title={`Switch to ${theme === "light" ? "Dark" : "Light"} Mode`}
            aria-label={`Switch to ${theme === "light" ? "Dark" : "Light"} Mode`}
          >
            <span key={theme} className="theme-icon">
              {theme === "light" ? <Moon size={17} /> : <Sun size={17} />}
            </span>
          </button>
        </div>
      </header>

      {visibleError && (
        <div className="error-banner mono" role="alert">
          <span>{visibleError}</span>
          <button
            type="button"
            className="banner-close"
            onClick={() => {
              setActionError(null);
              if (rawBackendErr) setDismissedBackendErr(rawBackendErr);
            }}
            aria-label="Dismiss error"
          >
            <X size={15} />
          </button>
        </div>
      )}

      {!status ? (
        <section className="module">
          <p className="mono" style={{ margin: 0, fontSize: "0.84rem", color: "var(--ink-muted)" }}>
            Connecting to Virpn engine on :8787...
          </p>
        </section>
      ) : (
        <main className="workspace">
          {tab === "control" && (
            <div
              id="panel-control"
              role="tabpanel"
              aria-labelledby="tab-control"
              className="control-grid"
            >
              {/* PINNED SLOT (Top-Left, never shifts size or position across states) */}
              <div className="span-5">
                <PowerSwitch
                  state={status.state}
                  mode={status.mode}
                  selectedMode={selectedMode}
                  routingEngine={status.routing_engine}
                  uptimeSeconds={displayUptime}
                  bootstrapProgress={progress}
                  busy={busy}
                  onSelectMode={handleSelectMode}
                  onToggle={handleToggle}
                />
              </div>

              {/* DYNAMIC RIGHT STAGE (Morphs: ModeContext -> Bootstrap Telemetry -> Identity & Shield) */}
              {!isConnected && !isConnecting && (
                <div key="right-off" className="span-7 morph-in">
                  <ModeContextPanel
                    selectedMode={selectedMode}
                    connected={false}
                    rules={status.rules}
                    saving={savingRules}
                    onSaveRules={handleSaveRules}
                    onNotify={showToast}
                  />
                </div>
              )}

              {isConnecting && (
                <div key="right-linking" className="span-7 morph-in">
                  <section className="module">
                    <div className="module-label">
                      <span>02 / Live Tor Handshake Telemetry</span>
                      <span className="mono">{progress}%</span>
                    </div>

                    <div className="bootstrap-stage">
                      <div className="bootstrap-beacon">
                        <div className="onion-rings" aria-hidden="true">
                          <span className="onion-ring" />
                          <span className="onion-ring" />
                          <span className="onion-core" />
                        </div>
                        <div>
                          <div className="dot-font" style={{ fontSize: "1.2rem" }}>
                            WRAPPING ONION LAYERS
                          </div>
                          <div className="ip-meta mono">
                            NEGOTIATING 3-HOP GUARD → MIDDLE → EXIT CIRCUIT
                          </div>
                        </div>
                      </div>

                      <div
                        className="dot-progress"
                        role="progressbar"
                        aria-valuenow={progress}
                        aria-valuemin={0}
                        aria-valuemax={100}
                      >
                        {BOOTSTRAP_DOTS.map((step) => (
                          <span
                            key={step}
                            className={`dot-progress-cell ${progress >= step ? "filled" : ""}`}
                          />
                        ))}
                      </div>

                      <div className="stage-steps mono">
                        <div className={`stage-step ${progress >= 10 ? "done" : ""}`}>
                          01 · CONTROLPORT
                        </div>
                        <div className={`stage-step ${progress >= 40 ? "done" : ""}`}>
                          02 · CONSENSUS
                        </div>
                        <div className={`stage-step ${progress >= 75 ? "done" : ""}`}>
                          03 · GUARD RELAY
                        </div>
                        <div className={`stage-step ${progress >= 95 ? "done" : ""}`}>
                          04 · 3-HOP TUNNEL
                        </div>
                      </div>
                    </div>
                  </section>
                </div>
              )}

              {isConnected && (
                <div key="right-on" className="span-7 morph-in">
                  <LeakShieldCard
                    state={status.state}
                    routingEngine={status.routing_engine}
                    shield={status.leak_shield}
                    rotating={rotating}
                    onRotate={handleRotate}
                    onNotify={showToast}
                  />
                </div>
              )}

              {/* DYNAMIC BOTTOM ROW (Morphs: Standby Strip -> Live 3-Hop Circuit + Mode Controls) */}
              {!isConnected && !isConnecting && (
                <div key="bottom-off" className="span-12 morph-in">
                  <div className="standby-bar mono">
                    <span>STANDBY · ORIGINAL ISP IP VISIBLE · NO ACTIVE ONION CIRCUIT</span>
                    <span>FLIP MASTER SWITCH TO WRAP TRAFFIC ACROSS 3 TOR RELAYS</span>
                  </div>
                </div>
              )}

              {isConnecting && (
                <div key="bottom-linking" className="span-12 morph-in">
                  <ModeContextPanel
                    selectedMode={selectedMode}
                    connected={false}
                    rules={status.rules}
                    saving={savingRules}
                    onSaveRules={handleSaveRules}
                    onNotify={showToast}
                  />
                </div>
              )}

              {isConnected && (
                <>
                  <div key="bottom-circuit" className="span-8 morph-in">
                    <CircuitVisualizer circuit={status.active_circuit} />
                  </div>

                  <div key="bottom-context" className="span-4 morph-in">
                    <ModeContextPanel
                      selectedMode={selectedMode}
                      connected={true}
                      rules={status.rules}
                      saving={savingRules}
                      onSaveRules={handleSaveRules}
                      onNotify={showToast}
                    />
                  </div>
                </>
              )}
            </div>
          )}

          {tab === "routing" && (
            <div id="panel-routing" role="tabpanel" aria-labelledby="tab-routing">
              <RulesPanel
                rules={status.rules}
                saving={savingRules}
                onSave={handleSaveRules}
              />
            </div>
          )}

          {tab === "phone" && (
            <div id="panel-phone" role="tabpanel" aria-labelledby="tab-phone">
              <MobileCompanion
                wifiGatewayActive={isConnected && status.mode === "wifi_gateway"}
                onNotify={showToast}
              />
            </div>
          )}
        </main>
      )}

      {toast && (
        <div className="toast mono" role="status" aria-live="polite">
          {toast}
        </div>
      )}
    </div>
  );
}
