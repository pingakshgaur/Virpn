<div align="center">

<img src="packaging/virpn-logo-master.png" alt="Virpn Logo" width="136" />

<h1>Virpn</h1>

### The open onion privacy layer for your laptop and phone.

Your devices talk to the internet every second. Virpn wraps them in a real 3-hop Tor onion circuit—on your Windows PC, on any Android phone, or shared together over your home Wi-Fi—with the entire stack running locally on your own hardware. A free, zero-server alternative to paid subscription VPNs.

<br/>

<p>
  <a href="https://github.com/pingakshgaur/Virpn/releases/latest"><img src="https://img.shields.io/badge/release-v0.4.0-2F81F7?style=flat" alt="Release v0.4.0" /></a>
  <img src="https://img.shields.io/badge/protocol-Link%20v1-2DA44E?style=flat" alt="Protocol Link v1" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-2F81F7?style=flat" alt="MIT License" /></a>
  <img src="https://img.shields.io/badge/PRs-welcome-2F81F7?style=flat" alt="PRs Welcome" />
</p>

<p>
  <a href="https://github.com/pingakshgaur/Virpn/releases/download/v0.4.0/Virpn-Setup-0.4.0.exe"><img src="https://img.shields.io/badge/DOWNLOAD-WINDOWS-000000?style=for-the-badge&labelColor=555555&logo=data%3Aimage%2Fsvg%2Bxml%3Bbase64%2CPHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAyNCAyNCIgZmlsbD0id2hpdGUiPjxwYXRoIGQ9Ik0wIDMuNDQ5TDkuNzUgMi4xdjkuNDUxSDBtMTAuOTQ5LTkuNjAyTDI0IDB2MTEuNEgxMC45NDlNMCAxMi42aDkuNzV2OS40NTFMMCAyMC42OTlNMTAuOTQ5IDEyLjZIMjRWMjRsLTEyLjktMS44MDEiLz48L3N2Zz4%3D" alt="Download Windows Installer (.exe)" /></a>
  &nbsp;
  <a href="https://github.com/pingakshgaur/Virpn/releases/download/v0.4.0/Virpn-v0.4.0-Fresh.apk"><img src="https://img.shields.io/badge/DOWNLOAD-ANDROID-000000?style=for-the-badge&labelColor=555555&logo=android&logoColor=white" alt="Download Android APK (Fresh v4)" /></a>
  &nbsp;
  <a href="https://github.com/pingakshgaur/Virpn/releases/download/v0.4.0/Virpn-v0.4.0-Update.apk"><img src="https://img.shields.io/badge/UPDATE-ANDROID-000000?style=for-the-badge&labelColor=555555&logo=android&logoColor=white" alt="Update Android APK (In-Place)" /></a>
  &nbsp;
  <a href="https://github.com/pingakshgaur/Virpn/releases/download/v0.4.0/Virpn-Portable-win64.zip"><img src="https://img.shields.io/badge/PORTABLE-WINDOWS-000000?style=for-the-badge&labelColor=555555&logo=data%3Aimage%2Fsvg%2Bxml%3Bbase64%2CPHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAyNCAyNCIgZmlsbD0id2hpdGUiPjxwYXRoIGQ9Ik0wIDMuNDQ5TDkuNzUgMi4xdjkuNDUxSDBtMTAuOTQ5LTkuNjAyTDI0IDB2MTEuNEgxMC45NDlNMCAxMi42aDkuNzV2OS40NTFMMCAyMC42OTlNMTAuOTQ5IDEyLjZIMjRWMjRsLTEyLjktMS44MDEiLz48L3N2Zz4%3D" alt="Download Windows Portable (.zip)" /></a>
</p>

</div>

---

## What Is Virpn?

Virpn turns your **Windows PC** and **Android phone** into a unified, one-switch **Glass-Box Onion VPN**. Instead of trusting a paid third-party VPN server, Virpn routes your traffic locally through the official **Tor 3-hop network** (`Guard → Middle → Exit`) with live IP verification, instant circuit rotation, and a tactile Nothing-OS monochrome UI.

<table>
  <tr>
    <td width="33%" valign="top">
      <h3>Full Onion</h3>
      <p>Routes all device traffic &amp; DNS through 3 encrypted Tor relays. Blocks IPv6 and raw UDP leaks automatically.</p>
      <code>PC + Android</code>
    </td>
    <td width="33%" valign="top">
      <h3>Split Mode</h3>
      <p>Keep browsers private behind Tor while letting trusted apps &amp; sites (UPI, Banking, Calls, Games) use fast direct internet.</p>
      <code>1-Tap Exceptions</code>
    </td>
    <td width="33%" valign="top">
      <h3>Wi-Fi Hub</h3>
      <p>Share your laptop&apos;s live Tor tunnel with your phone over home Wi-Fi — both devices stay protected on one circuit.</p>
      <code>Cross-Version v1</code>
    </td>
  </tr>
</table>

---

## Live Preview (PC &amp; Android)

<table>
  <tr>
    <td width="68%" align="center" valign="top">
      <strong>Windows Desktop App · Interactive Walkthrough</strong><br/><br/>
      <img src="docs/media/pc-demo.gif" alt="Virpn Windows Desktop Demo" width="100%" />
    </td>
    <td width="32%" align="center" valign="top">
      <strong>Android App · Walkthrough</strong><br/><br/>
      <img src="docs/media/mobile-demo.gif" alt="Virpn Android App Demo" width="100%" />
    </td>
  </tr>
</table>

<details open>
<summary><strong>Snapshots — Light &amp; OLED Dark Mode (PC &amp; Mobile)</strong></summary>
<br/>

<table>
  <tr>
    <td width="50%" align="center">
      <img src="docs/media/pc-light-connected.png" alt="Virpn PC Light Mode" width="100%" /><br/>
      <sub><strong>Windows PC</strong> — Matte Alabaster Light Mode (3-Hop Tor Circuit)</sub>
    </td>
    <td width="50%" align="center">
      <img src="docs/media/pc-dark-connected.png" alt="Virpn PC Dark Mode" width="100%" /><br/>
      <sub><strong>Windows PC</strong> — OLED Dark Mode</sub>
    </td>
  </tr>
</table>

<table>
  <tr>
    <td width="27%" align="center">
      <img src="docs/media/mobile-shield-light.png" alt="Virpn Mobile Shield Light" width="100%" /><br/>
      <sub><strong>Android</strong> — Shield (Light)</sub>
    </td>
    <td width="27%" align="center">
      <img src="docs/media/mobile-shield-dark.png" alt="Virpn Mobile Shield Dark" width="100%" /><br/>
      <sub><strong>Android</strong> — Shield (OLED Dark)</sub>
    </td>
    <td width="46%" align="center">
      <img src="docs/media/mobile-split-hub.png" alt="Virpn Mobile Split and PC Wi-Fi Hub" width="100%" /><br/>
      <sub><strong>Android</strong> — Split Mode Exceptions &amp; 1-Tap PC Wi-Fi Hub</sub>
    </td>
  </tr>
</table>

</details>

---

## How Traffic Flows

```mermaid
flowchart LR
  subgraph Devices["Your Devices"]
    PC["Windows PC\nVirpn.exe"]
    PH["Android Phone\nVirpn APK"]
  end

  subgraph Engine["Local Tunnel Engine"]
    SB["sing-box + Wintun / Sys Proxy\n(Windows)"]
    HEV["Android VpnService\nhev-socks5-tunnel + mapdns"]
  end

  subgraph Onion["3-Hop Tor Network"]
    G["01 · Guard Relay"] --> M["02 · Middle Relay"] --> E["03 · Exit Node\nNew Public IP"]
  end

  PC --> SB --> G
  PH -- "Away (5G / Public Wi-Fi)" --> HEV --> G
  PH -- "Home Wi-Fi Hub (:10808)" --> SB
```

---

## Backend at a Glance

Virpn runs **100% locally** on your hardware by orchestrating battle-tested open-source networking engines behind a clean control plane:

<table>
  <tr>
    <td width="50%" valign="top">
      <h4>1. Tor Onion Engine</h4>
      <p><strong>Windows:</strong> Official <code>tor.exe</code> managed via Tor ControlPort.<br/>
      <strong>Android:</strong> Bundled native <code>libtor.so</code> (arm64, armv7, x86, x64).</p>
      <ul>
        <li>Builds 3-hop circuits &amp; resolves relay countries via offline GeoIP</li>
        <li>Instant identity rotation (<code>SIGNAL NEWNYM</code>) &amp; country pinning</li>
        <li>Auto-purges stale consensus caches (&gt;48h) &amp; self-heals port collisions</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h4>2. Packet &amp; DNS Tunnel</h4>
      <p><strong>Windows:</strong> <code>sing-box</code> (Wintun TUN as Admin, or zero-UAC System Proxy).<br/>
      <strong>Android:</strong> Native <code>VpnService</code> + <code>hev-socks5-tunnel</code> (MTU 1500).</p>
      <ul>
        <li>Forces DNS through Tor (<code>tor-dns</code> / <code>mapdns</code>) — zero DNS leaks</li>
        <li>Captures IPv6 &amp; blocks non-DNS UDP leaks</li>
        <li>Keeps local LAN (<code>192.168.x.x</code>, <code>10.x.x.x</code>) reachable</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h4>3. FastAPI Control &amp; Link Protocol v1</h4>
      <p><strong>Windows:</strong> Embedded Python FastAPI + WebSocket (<code>:8787</code>) inside native Edge WebView2 + System Tray (<code>desktop.py</code>).</p>
      <ul>
        <li>Live real-time telemetry pushed over <code>/ws/live</code></li>
        <li><code>/api/virpn/link</code> &amp; <code>/api/virpn/enable-hub</code> for cross-version PC ↔ Phone linking</li>
        <li>Fail-closed <code>/proxy.pac</code> + mixed SOCKS5/HTTP Wi-Fi Hub on <code>:10808</code></li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h4>4. Honest Watchdog &amp; Verification</h4>
      <p><strong>Both Platforms:</strong> Never fakes &ldquo;Protected&rdquo; when a tunnel drops.</p>
      <ul>
        <li>Verifies real Tor exit IP over zero-leak SOCKS5h before showing live</li>
        <li>Live 15s health watchdog + <code>TProxyGetStats()</code> byte counters on Android</li>
        <li>Handles Wi-Fi ↔ 5G switches &amp; OEM background kills automatically</li>
      </ul>
    </td>
  </tr>
</table>

---

## Quick Start &amp; Releases

Download ready-to-install Windows EXEs and Android APKs directly from the **[Releases](https://github.com/pingakshgaur/Virpn/releases/latest)** panel on the right.

<table>
  <tr>
    <td width="50%" valign="top">
      <h4>Windows PC (v0.4.0)</h4>
      <ol>
        <li>Download &amp; run <code>Virpn-Setup-0.4.0.exe</code> from <a href="https://github.com/pingakshgaur/Virpn/releases/latest">Releases</a> (defaults to <code>C:\Program Files\Virpn</code>, adds Desktop icon &amp; local-subnet Wi-Fi Hub firewall rules).</li>
        <li>Launch <strong>Virpn</strong> and flip the Master Switch to <strong>ON</strong>.</li>
        <li>Optional: extract <code>Virpn-Portable-win64.zip</code> to run without installing.</li>
      </ol>
    </td>
    <td width="50%" valign="top">
      <h4>Android 10–15 (v0.4.0)</h4>
      <ul>
        <li><strong>New install / clean v4:</strong> Install <code>Virpn-v0.4.0-Fresh.apk</code> from <a href="https://github.com/pingakshgaur/Virpn/releases/latest">Releases</a>.</li>
        <li><strong>Upgrade existing v0.2/v0.3 without uninstalling:</strong> Install <code>Virpn-v0.4.0-Update.apk</code>.</li>
        <li><strong>Wi-Fi Hub:</strong> Open <em>Hub</em> tab → enter Laptop IP → tap <em>Connect via PC</em>.</li>
      </ul>
    </td>
  </tr>
</table>

---

## Build From Source

```powershell
# 1. Fetch official Windows Tor, sing-box & Wintun binaries (first time)
.\scripts\setup-engines.ps1

# 2. Build standalone Virpn.exe, Portable ZIP & Virpn-Setup-0.4.0.exe
.\scripts\build-exe.ps1

# 3. Build Android APKs (Virpn-v0.4.0-Update.apk + Virpn-v0.4.0-Fresh.apk)
.\scripts\build-apk.ps1
```

<details>
<summary><strong>Repository Structure</strong></summary>

```text
virpn/
├── backend/          # Python FastAPI API, TorController, SingBoxManager & desktop.py
├── frontend/         # React + TypeScript + Vite Nothing-OS desktop/PWA UI
├── mobile/           # Universal Kotlin Android 10–15 app (libtor.so + hev-socks5-tunnel)
├── docs/media/       # PC & Android snapshots and animated walkthrough GIFs
├── packaging/        # 3D master logo, icon generator & Inno Setup installer script
├── scripts/          # Automated engine setup, dev, EXE build & APK build scripts
└── release/          # Compiled EXE, Setup installer, Portable ZIP & Android APKs
```

</details>
