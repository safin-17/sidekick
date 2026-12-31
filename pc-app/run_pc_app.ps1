$ErrorActionPreference = "Stop"
$PcDir = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $PcDir

$env:PATH = "D:\Software setup\Node.js;$env:PATH"

if (-not (Test-Path ".venv\Scripts\python.exe")) {
    Write-Host "Creating Python virtual environment..." -ForegroundColor Cyan
    python -m venv .venv
    .\.venv\Scripts\pip.exe install --upgrade pip
    .\.venv\Scripts\pip.exe install -r requirements.txt
}

if (-not (Test-Path "frontend\dist\index.html")) {
    Write-Host "Building React/Tailwind frontend..." -ForegroundColor Cyan
    Push-Location frontend
    npm install
    npm run build
    Pop-Location
}

Write-Host "Launching SideKick Companion..." -ForegroundColor Green
.\.venv\Scripts\python.exe -m backend.desktop @args
