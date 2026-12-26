<#
.SYNOPSIS
  Compiles Virpn Android v0.4.0 APKs using the portable JDK 17, Android SDK (API 35),
  and Gradle 8.11.1 under %LOCALAPPDATA%\Android\.

  Produces two verified APKs in release\:
    1. Virpn-v0.4.0-Update.apk — Signed with the exact same keystore as v0.2.x / v0.3.0-Update
       so existing users can install directly without uninstalling or losing settings.
    2. Virpn-v0.4.0-Fresh.apk  — Signed with Virpn's persistent 25-year release certificate
       (mobile\keystore\virpn-release.jks) for clean v4 installs and release-channel updates.
#>

$ErrorActionPreference = "Stop"

$ProjectRoot = Split-Path -Parent $PSScriptRoot
$MobileDir = Join-Path $ProjectRoot "mobile"
$ReleaseDir = Join-Path $ProjectRoot "release"
$KeystoreDir = Join-Path $MobileDir "keystore"
$ReleaseKeystore = Join-Path $KeystoreDir "virpn-release.jks"
$ReleaseAlias = "virpn-release"
$ReleasePass = "virpn-onion-2026"

$ToolsRoot = "$env:LOCALAPPDATA\Android"
$env:JAVA_HOME = Join-Path $ToolsRoot "jdk-17"
$env:ANDROID_HOME = Join-Path $ToolsRoot "Sdk"
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$GradleBat = Join-Path $ToolsRoot "gradle-8.11.1\bin\gradle.bat"
$KeytoolExe = Join-Path $env:JAVA_HOME "bin\keytool.exe"
$BuildToolsDir = Join-Path $env:ANDROID_HOME "build-tools\35.0.0"
$ApksignerBat = Join-Path $BuildToolsDir "apksigner.bat"
$ZipalignExe = Join-Path $BuildToolsDir "zipalign.exe"

if (-not (Test-Path "$env:JAVA_HOME\bin\java.exe")) { throw "JDK 17 missing at $env:JAVA_HOME" }
if (-not (Test-Path "$env:ANDROID_HOME\platforms\android-35")) { throw "Android API 35 platform missing in $env:ANDROID_HOME" }
if (-not (Test-Path $GradleBat)) { throw "Gradle 8.11.1 missing at $GradleBat" }

$AarPath = Join-Path $MobileDir "app\libs\hev-socks5-tunnel.aar"
if (-not (Test-Path $AarPath)) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $AarPath) | Out-Null
    Write-Host "Downloading prebuilt hev-socks5-tunnel.aar..." -ForegroundColor Cyan
    curl.exe -fSL -o $AarPath "https://github.com/heiher/hev-socks5-tunnel/releases/download/2.21.0/hev-socks5-tunnel.aar"
}

# Create persistent 25-year release keystore once for Fresh/Release channel APKs
if (-not (Test-Path $ReleaseKeystore)) {
    New-Item -ItemType Directory -Force -Path $KeystoreDir | Out-Null
    Write-Host "Generating persistent 25-year Virpn release keystore..." -ForegroundColor Cyan
    & $KeytoolExe -genkeypair -v `
        -keystore $ReleaseKeystore `
        -alias $ReleaseAlias `
        -keyalg RSA -keysize 2048 -validity 9125 `
        -storepass $ReleasePass -keypass $ReleasePass `
        -dname "CN=Virpn, OU=Mobile, O=Virpn, L=Local, ST=Local, C=IN"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed to create release keystore." }
}

Write-Host "Compiling Virpn Android v0.4.0 (Universal Android 10-15 + Native PC Wi-Fi Hub)..." -ForegroundColor Cyan
Push-Location $MobileDir
try {
    & $GradleBat assembleRelease --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "Gradle assembleRelease failed." }
} finally {
    Pop-Location
}

$BuiltApk = Join-Path $MobileDir "app\build\outputs\apk\release\app-release.apk"
if (-not (Test-Path $BuiltApk)) { throw "Expected APK not found at $BuiltApk" }

New-Item -ItemType Directory -Force -Path $ReleaseDir | Out-Null

# 1. Update APK (exact same v0.2.x / v0.3.0-Update signing cert -> in-place update without uninstall!)
$UpdateApk = Join-Path $ReleaseDir "Virpn-v0.4.0-Update.apk"
Copy-Item -Path $BuiltApk -Destination $UpdateApk -Force

# 2. Fresh APK (zipaligned + signed with persistent 25-year Virpn release keystore)
$FreshApk = Join-Path $ReleaseDir "Virpn-v0.4.0-Fresh.apk"
$TempAligned = Join-Path $ReleaseDir "virpn-aligned.tmp.apk"
if (Test-Path $TempAligned) { Remove-Item $TempAligned -Force }
if (Test-Path $FreshApk) { Remove-Item $FreshApk -Force }

& $ZipalignExe -f -p 4 $BuiltApk $TempAligned
if ($LASTEXITCODE -ne 0) { throw "zipalign failed." }

& $ApksignerBat sign `
    --ks $ReleaseKeystore `
    --ks-key-alias $ReleaseAlias `
    --ks-pass "pass:$ReleasePass" `
    --key-pass "pass:$ReleasePass" `
    --v1-signing-enabled true `
    --v2-signing-enabled true `
    --v3-signing-enabled true `
    --out $FreshApk `
    $TempAligned
if ($LASTEXITCODE -ne 0) { throw "apksigner failed for Fresh APK." }

Remove-Item $TempAligned -Force -ErrorAction SilentlyContinue
Remove-Item "$FreshApk.idsig" -Force -ErrorAction SilentlyContinue

Write-Host "`n=== Virpn Android v0.4.0 APKs Ready ===" -ForegroundColor Green
Write-Host ("Update APK (in-place over v0.2/v0.3-Update): $UpdateApk (" + [math]::Round((Get-Item $UpdateApk).Length / 1MB, 2) + " MB)") -ForegroundColor Green
Write-Host ("Fresh  APK (standalone v4 / v0.3-Fresh):     $FreshApk (" + [math]::Round((Get-Item $FreshApk).Length / 1MB, 2) + " MB)") -ForegroundColor Green
