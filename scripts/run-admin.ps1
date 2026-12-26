<#
.SYNOPSIS
  Launches Virpn backend with Administrator privileges (required by Windows Wintun
  for system-wide Full Onion & Split-Onion TUN modes) and ensures Private-network
  Windows Firewall rules allow your OnePlus phone on Home Wi-Fi to reach ports 8787 & 10808.
#>

$ProjectRoot = Split-Path -Parent $PSScriptRoot
$BackendDir = Join-Path $ProjectRoot "backend"
$VenvPython = Join-Path $BackendDir ".venv\Scripts\python.exe"

$isAdmin = ([Security.Principal.WindowsPrincipal] [Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole(
    [Security.Principal.WindowsBuiltInRole]::Administrator
)

if (-not $isAdmin) {
    Write-Host "Requesting Administrator elevation for Wintun TUN support..." -ForegroundColor Cyan
    Start-Process powershell -Verb RunAs -ArgumentList "-NoExit", "-ExecutionPolicy", "Bypass", "-File", "`"$PSCommandPath`""
    exit 0
}

# Ensure Private Wi-Fi Firewall rules exist for OnePlus companion & Wi-Fi Gateway
$rules = @(
    @{ Name = "Virpn-API-Private"; Port = 8787 },
    @{ Name = "Virpn-WiFi-Gateway-Private"; Port = 10808 }
)
foreach ($r in $rules) {
    if (-not (Get-NetFirewallRule -DisplayName $r.Name -ErrorAction SilentlyContinue)) {
        New-NetFirewallRule -DisplayName $r.Name -Direction Inbound -Protocol TCP -LocalPort $r.Port -Profile Private -Action Allow | Out-Null
        Write-Host "Added Private Wi-Fi firewall rule: $($r.Name) (TCP $($r.Port))" -ForegroundColor Green
    }
}

Write-Host "Starting Virpn Backend (Administrator / Wintun TUN enabled) on http://0.0.0.0:8787 ..." -ForegroundColor Green
Set-Location $BackendDir
& $VenvPython -m uvicorn app.main:app --host 0.0.0.0 --port 8787
