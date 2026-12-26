<#
.SYNOPSIS
  Downloads and extracts the official open-source VPN engines for Virpn:
    1. Tor Expert Bundle (torproject.org)     -> engines\tor\
    2. sing-box Windows amd64 (SagerNet)      -> engines\sing-box\sing-box.exe
    3. Wintun signed driver (wintun.net)      -> engines\sing-box\wintun.dll
#>

$ErrorActionPreference = "Stop"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$ProjectRoot = Split-Path -Parent $PSScriptRoot
$EnginesDir = Join-Path $ProjectRoot "engines"
$TorDir = Join-Path $EnginesDir "tor"
$SingBoxDir = Join-Path $EnginesDir "sing-box"
$TempDir = Join-Path $EnginesDir "_tmp"

New-Item -ItemType Directory -Force -Path $TorDir, $SingBoxDir, $TempDir | Out-Null

try {
    # 1. Tor Expert Bundle (Windows x86_64)
    $TorExe = Join-Path $TorDir "tor.exe"
    if (-not (Test-Path $TorExe)) {
        Write-Host "[1/3] Fetching latest Tor Expert Bundle metadata..." -ForegroundColor Cyan
        $torUrl = $null
        try {
            $meta = Invoke-RestMethod -Uri "https://aus1.torproject.org/torbrowser/update_3/release/downloads.json" -TimeoutSec 20
            $ver = $meta.version
            if ($ver) {
                $torUrl = "https://dist.torproject.org/torbrowser/$ver/tor-expert-bundle-windows-x86_64-$ver.tar.gz"
            }
        } catch {
            Write-Host "Metadata fetch fallback..." -ForegroundColor Yellow
        }
        if (-not $torUrl) {
            $torUrl = "https://dist.torproject.org/torbrowser/16.0.4/tor-expert-bundle-windows-x86_64-16.0.4.tar.gz"
        }

        $torArchive = Join-Path $TempDir "tor-expert-bundle.tar.gz"
        Write-Host "      Downloading $torUrl ..."
        Invoke-WebRequest -Uri $torUrl -OutFile $torArchive -UseBasicParsing

        $torExtract = Join-Path $TempDir "tor-extract"
        New-Item -ItemType Directory -Force -Path $torExtract | Out-Null
        tar -xzf $torArchive -C $torExtract

        # Move tor binary/DLLs into engines\tor\ and geoip data into engines\tor\data\
        $innerTor = Join-Path $torExtract "tor"
        $innerData = Join-Path $torExtract "data"
        if (Test-Path $innerTor) {
            Copy-Item -Path (Join-Path $innerTor "*") -Destination $TorDir -Recurse -Force
        }
        if (Test-Path $innerData) {
            $torDataDest = Join-Path $TorDir "data"
            New-Item -ItemType Directory -Force -Path $torDataDest | Out-Null
            Copy-Item -Path (Join-Path $innerData "*") -Destination $torDataDest -Recurse -Force
        }
        Write-Host "      Tor installed at $TorExe" -ForegroundColor Green
    } else {
        Write-Host "[1/3] Tor already present at $TorExe" -ForegroundColor Green
    }

    # 2. sing-box (Windows amd64)
    $SingBoxExe = Join-Path $SingBoxDir "sing-box.exe"
    if (-not (Test-Path $SingBoxExe)) {
        Write-Host "[2/3] Fetching latest SagerNet/sing-box release..." -ForegroundColor Cyan
        $release = Invoke-RestMethod -Uri "https://api.github.com/repos/SagerNet/sing-box/releases/latest" -Headers @{ "User-Agent" = "Virpn-Setup" } -TimeoutSec 20
        $asset = $release.assets | Where-Object { $_.name -match "windows-amd64\.zip$" -and $_.name -notmatch "legacy|fips" } | Select-Object -First 1
        if (-not $asset) {
            throw "Could not find windows-amd64.zip asset in latest sing-box release."
        }

        $sbArchive = Join-Path $TempDir $asset.name
        Write-Host "      Downloading $($asset.browser_download_url) ..."
        Invoke-WebRequest -Uri $asset.browser_download_url -OutFile $sbArchive -UseBasicParsing

        $sbExtract = Join-Path $TempDir "singbox-extract"
        Expand-Archive -Path $sbArchive -DestinationPath $sbExtract -Force
        $foundExe = Get-ChildItem -Path $sbExtract -Filter "sing-box.exe" -Recurse | Select-Object -First 1
        if (-not $foundExe) {
            throw "sing-box.exe not found inside extracted archive."
        }
        Copy-Item -Path $foundExe.FullName -Destination $SingBoxExe -Force
        Write-Host "      sing-box installed at $SingBoxExe" -ForegroundColor Green
    } else {
        Write-Host "[2/3] sing-box already present at $SingBoxExe" -ForegroundColor Green
    }

    # 3. Wintun signed driver (wintun.dll amd64)
    $WintunDll = Join-Path $SingBoxDir "wintun.dll"
    if (-not (Test-Path $WintunDll)) {
        Write-Host "[3/3] Downloading official Wintun driver (wintun.net)..." -ForegroundColor Cyan
        $wtArchive = Join-Path $TempDir "wintun.zip"
        Invoke-WebRequest -Uri "https://www.wintun.net/builds/wintun-0.14.1.zip" -OutFile $wtArchive -UseBasicParsing

        $wtExtract = Join-Path $TempDir "wintun-extract"
        Expand-Archive -Path $wtArchive -DestinationPath $wtExtract -Force
        $foundDll = Join-Path $wtExtract "wintun\bin\amd64\wintun.dll"
        if (-not (Test-Path $foundDll)) {
            throw "wintun.dll (amd64) not found inside wintun archive."
        }
        Copy-Item -Path $foundDll -Destination $WintunDll -Force
        Write-Host "      wintun.dll installed at $WintunDll" -ForegroundColor Green
    } else {
        Write-Host "[3/3] wintun.dll already present at $WintunDll" -ForegroundColor Green
    }

    Write-Host "`n=== Verification ===" -ForegroundColor Cyan
    & $TorExe --version | Select-Object -First 2
    & $SingBoxExe version | Select-Object -First 3
    Write-Host "Wintun DLL: $((Get-Item $WintunDll).Length) bytes"
} finally {
    if (Test-Path $TempDir) {
        Remove-Item -Path $TempDir -Recurse -Force -ErrorAction SilentlyContinue
    }
}
