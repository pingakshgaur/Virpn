import { Fragment, useState } from "react";
import type { CircuitHop, CircuitInfo } from "../types/vpn";

interface CircuitVisualizerProps {
  circuit: CircuitInfo | null;
}

export function CircuitVisualizer({ circuit }: CircuitVisualizerProps) {
  const [selectedFp, setSelectedFp] = useState<string | null>(null);

  const activeHop: CircuitHop | null =
    circuit?.hops.find((h) => h.fingerprint === selectedFp) ??
    circuit?.hops[circuit.hops.length - 1] ??
    null;

  return (
    <section className="module morph-in">
      <div className="module-label">
        <span>03 / Live 3-Hop Onion Circuit</span>
        <span className="mono">{circuit ? `CIRCUIT #${circuit.circuit_id}` : "BUILDING..."}</span>
      </div>

      {!circuit ? (
        <div className="body-copy mono">Negotiating 3-hop Tor circuit relays...</div>
      ) : (
        <>
          {/* Keyed by circuit_id so rotating IP replays the staggered hop lock-in animation */}
          <div key={circuit.circuit_id} className="schematic-connected">
            <div className="hop-card static">
              <div className="hop-kicker">
                <span>00 · LOCAL</span>
              </div>
              <div className="hop-cc dot-font">PC</div>
              <div className="hop-sub">This device</div>
            </div>

            {circuit.hops.map((hop, idx) => {
              const isSelected = activeHop?.fingerprint === hop.fingerprint;
              const isExit = hop.role === "exit";
              return (
                <Fragment key={`${hop.role}-${hop.fingerprint}`}>
                  <div
                    className={`hop-connector ${idx === 1 ? "delay-1" : idx === 2 ? "delay-2" : ""}`}
                    aria-hidden="true"
                  >
                    <span className="hop-connector-dot" />
                  </div>

                  <button
                    type="button"
                    className={`hop-card stagger-${idx + 1} ${isSelected ? "selected" : ""}`}
                    onClick={() => setSelectedFp(hop.fingerprint)}
                    aria-pressed={isSelected}
                  >
                    <div className="hop-kicker">
                      <span>
                        0{idx + 1} · {hop.role}
                      </span>
                      {isExit && <span className="status-led sm beacon" title="Exit Relay" />}
                    </div>
                    <div className="hop-cc dot-font">{hop.country_code}</div>
                    <div className="hop-sub" title={hop.country_name}>
                      {hop.country_name}
                    </div>
                  </button>
                </Fragment>
              );
            })}
          </div>

          {activeHop && (
            <div key={activeHop.fingerprint} className="hop-detail-drawer mono">
              <span>
                <strong>{activeHop.role.toUpperCase()}</strong> · {activeHop.nickname}
              </span>
              <span>IP {activeHop.ip}</span>
              <span>FP {activeHop.fingerprint}</span>
              <span>
                {activeHop.country_name} ({activeHop.country_code})
              </span>
            </div>
          )}
        </>
      )}
    </section>
  );
}
