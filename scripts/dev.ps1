<#
.SYNOPSIS
  Launches Virpn FastAPI backend (port 8787) and Vite TypeScript UI (port 5173).
#>

$ProjectRoot = Split-Path -Parent $PSScriptRoot
$BackendDir = Join-Path $ProjectRoot "backend"
$FrontendDir = Join-Path $ProjectRoot "frontend"
$VenvPython = Join-Path $BackendDir ".venv\Scripts\python.exe"

if (-not (Test-Path $VenvPython)) {
    Write-Host "Backend virtualenv not found. Create it first:" -ForegroundColor Yellow
    Write-Host "  cd `"$BackendDir`"; python -m venv .venv; .\.venv\Scripts\pip.exe install -r requirements.txt"
    exit 1
}

if (-not (Test-Path (Join-Path $FrontendDir "node_modules"))) {
    Write-Host "Frontend node_modules not found. Install dependencies first:" -ForegroundColor Yellow
    Write-Host "  cd `"$FrontendDir`"; npm.cmd install"
    exit 1
}

Write-Host "Starting Virpn FastAPI backend on http://0.0.0.0:8787 ..." -ForegroundColor Cyan
Start-Process powershell -ArgumentList "-NoExit", "-Command", "cd `"$BackendDir`"; & `"$VenvPython`" -m uvicorn app.main:app --host 0.0.0.0 --port 8787 --reload"

Write-Host "Starting Virpn TypeScript UI on http://localhost:5173 ..." -ForegroundColor Green
Start-Process powershell -ArgumentList "-NoExit", "-Command", "cd `"$FrontendDir`"; npm.cmd run dev"
