export type VpnMode = "full_onion" | "split_onion" | "wifi_gateway";

export type ConnectionState = "off" | "connecting" | "connected" | "error";

export type RoutingEngine = "off" | "wintun_tun" | "windows_system_proxy" | "simulated";

export interface CircuitHop {
  role: "guard" | "middle" | "exit";
  nickname: string;
  fingerprint: string;
  ip: string;
  country_code: string;
  country_name: string;
}

export interface CircuitInfo {
  circuit_id: string;
  status: string;
  hops: CircuitHop[];
  built_at: string | null;
}

export interface LeakShieldStatus {
  dns_over_tor: boolean;
  udp_blocked: boolean;
  ipv6_blocked: boolean;
  lan_accessible: boolean;
  verified_tor_exit: boolean;
  exit_ip: string | null;
  exit_country: string | null;
}

export interface RoutingRules {
  exit_country: string;
  bypass_processes: string[];
  bypass_domains: string[];
  auto_rotate_minutes: number;
  wifi_gateway_also_tunnels_laptop: boolean;
}

export interface VpnStatus {
  state: ConnectionState;
  mode: VpnMode;
  simulation_mode: boolean;
  is_admin: boolean;
  routing_engine: RoutingEngine;
  engines_detected: {
    tor?: boolean;
    sing_box?: boolean;
    wintun?: boolean;
  };
  uptime_seconds: number;
  bootstrap_progress: number;
  last_error: string | null;
  active_circuit: CircuitInfo | null;
  leak_shield: LeakShieldStatus;
  rules: RoutingRules;
  lan_ip: string;
  wifi_proxy_address: string | null;
  pac_url: string | null;
}

export interface MobileSyncInfo {
  device_target: string;
  dashboard_url: string;
  pac_url: string;
  wifi_proxy_host: string;
  wifi_proxy_port: number;
  wifi_gateway_active: boolean;
  singbox_mobile_profile: Record<string, unknown>;
  qr_payload_dashboard: string;
  qr_payload_pac: string;
}

export interface QrResponse {
  target: string;
  payload: string;
  qr_data_uri: string | null;
}
