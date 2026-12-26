<#
.SYNOPSIS
  Builds the standalone native Windows desktop application (release\Virpn\Virpn.exe),
  a portable shareable zip (release\Virpn-Portable-win64.zip), and (when Inno Setup 6
  is installed) the Windows Setup installer (release\Virpn-Setup-0.4.0.exe).
#>

$ErrorActionPreference = "Stop"

$ProjectRoot = Split-Path -Parent $PSScriptRoot
$BackendDir = Join-Path $ProjectRoot "backend"
$FrontendDir = Join-Path $ProjectRoot "frontend"
$EnginesDir = Join-Path $ProjectRoot "engines"
$PackagingDir = Join-Path $ProjectRoot "packaging"
$ReleaseDir = Join-Path $ProjectRoot "release"
$BuildDir = Join-Path $ProjectRoot "build"

$VenvPython = Join-Path $BackendDir ".venv\Scripts\python.exe"
$PyInstaller = Join-Path $BackendDir ".venv\Scripts\pyinstaller.exe"

if (-not (Test-Path $PyInstaller)) {
    throw "PyInstaller not found in backend\.venv. Run: pip install -r backend\requirements.txt"
}

if (-not (Test-Path (Join-Path $EnginesDir "tor\tor.exe")) -or -not (Test-Path (Join-Path $EnginesDir "sing-box\sing-box.exe"))) {
    throw "Official Tor / sing-box binaries missing in engines\. Run scripts\setup-engines.ps1 first."
}

Write-Host "`n[1/4] Generating virpn.ico..." -ForegroundColor Cyan
& $VenvPython (Join-Path $PackagingDir "generate_icon.py")
$IconPath = Join-Path $PackagingDir "virpn.ico"

Write-Host "`n[2/4] Building production TypeScript UI (frontend\dist)..." -ForegroundColor Cyan
Push-Location $FrontendDir
try {
    npm.cmd run build
    if ($LASTEXITCODE -ne 0) { throw "Frontend build failed." }
} finally {
    Pop-Location
}

Write-Host "`n[3/4] Freezing standalone Virpn.exe with PyInstaller..." -ForegroundColor Cyan
New-Item -ItemType Directory -Force -Path $ReleaseDir, $BuildDir | Out-Null

# Clean any prior case-variant output folder on Windows so folder & exe casing is exact (`Virpn`)
$TargetAppDir = Join-Path $ReleaseDir "Virpn"
if (Test-Path $TargetAppDir) { Remove-Item -Path $TargetAppDir -Recurse -Force }

$FrontendDist = Join-Path $FrontendDir "dist"
$TorDir = Join-Path $EnginesDir "tor"
$SingBoxDir = Join-Path $EnginesDir "sing-box"
$DesktopEntry = Join-Path $BackendDir "desktop.py"

& $PyInstaller `
    --noconfirm `
    --clean `
    --onedir `
    --windowed `
    --name "Virpn" `
    --icon "$IconPath" `
    --distpath "$ReleaseDir" `
    --workpath "$BuildDir\pyinstaller" `
    --specpath "$BuildDir" `
    --paths "$BackendDir" `
    --add-data "$FrontendDist;frontend_dist" `
    --add-data "$TorDir;engines/tor" `
    --add-data "$SingBoxDir;engines/sing-box" `
    --hidden-import "uvicorn.logging" `
    --hidden-import "uvicorn.loops.auto" `
    --hidden-import "uvicorn.protocols.http.auto" `
    --hidden-import "uvicorn.protocols.websockets.auto" `
    --hidden-import "uvicorn.lifespan.on" `
    --hidden-import "websockets" `
    --hidden-import "socksio" `
    --hidden-import "pystray._win32" `
    --collect-all "webview" `
    --collect-all "clr_loader" `
    --collect-all "pythonnet" `
    "$DesktopEntry"

if ($LASTEXITCODE -ne 0) { throw "PyInstaller build failed." }

$ExePath = Join-Path $ReleaseDir "Virpn\Virpn.exe"
Write-Host "      Built: $ExePath" -ForegroundColor Green

Write-Host "`n[4/4] Packaging portable ZIP & Windows Setup installer..." -ForegroundColor Cyan
Start-Sleep -Seconds 2
$ZipPath = Join-Path $ReleaseDir "Virpn-Portable-win64.zip"
if (Test-Path $ZipPath) { Remove-Item $ZipPath -Force }
for ($attempt = 1; $attempt -le 3; $attempt++) {
    try {
        Compress-Archive -Path (Join-Path $ReleaseDir "Virpn") -DestinationPath $ZipPath -CompressionLevel Optimal
        break
    } catch {
        if ($attempt -eq 3) { throw }
        Start-Sleep -Seconds 3
    }
}
Write-Host "      Portable ZIP: $ZipPath ($([math]::Round((Get-Item $ZipPath).Length / 1MB, 1)) MB)" -ForegroundColor Green

$Iscc = Get-Command iscc -ErrorAction SilentlyContinue
if (-not $Iscc) {
    $IsccPath = @(
        "$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe",
        "C:\Program Files (x86)\Inno Setup 6\ISCC.exe",
        "C:\Program Files\Inno Setup 6\ISCC.exe"
    ) | Where-Object { Test-Path $_ } | Select-Object -First 1
} else {
    $IsccPath = $Iscc.Source
}

if ($IsccPath) {
    Write-Host "      Inno Setup detected ($IsccPath). Building Virpn-Setup installer..." -ForegroundColor Cyan
    & $IsccPath (Join-Path $PackagingDir "virpn.iss")
    if ($LASTEXITCODE -ne 0) { throw "Inno Setup build failed." }
    Write-Host "      Installer ready in $ReleaseDir" -ForegroundColor Green
} else {
    Write-Host "      Inno Setup 6 not installed (optional). To also compile Virpn-Setup-0.1.0.exe:" -ForegroundColor Yellow
    Write-Host "        winget install JRSoftware.InnoSetup" -ForegroundColor Yellow
    Write-Host "        .\scripts\build-exe.ps1" -ForegroundColor Yellow
}

Write-Host "`n=== Build Complete ===" -ForegroundColor Green
