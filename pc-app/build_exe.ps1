$ErrorActionPreference = "Stop"
$PcDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent $PcDir
Set-Location $PcDir

$env:PATH = "D:\Software setup\Node.js;$env:PATH"

# Keep all build caches and temp files on D: (never C:).
$BuildCache = Join-Path $PcDir "build\_caches"
$env:PYINSTALLER_CONFIG_DIR = Join-Path $BuildCache "pyinstaller"
$env:npm_config_cache = Join-Path $BuildCache "npm"
$env:TEMP = Join-Path $BuildCache "tmp"
$env:TMP = $env:TEMP
New-Item -ItemType Directory -Path $env:PYINSTALLER_CONFIG_DIR, $env:npm_config_cache, $env:TEMP -Force | Out-Null

Write-Host "0/5 Stopping any running SideKick processes..." -ForegroundColor Cyan
Get-Process -Name "SideKick" -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Milliseconds 400

Write-Host "1/5 Generating matching Nano Banana PC icon..." -ForegroundColor Cyan
.\.venv\Scripts\python.exe (Join-Path $RepoRoot "shared\assets\generate_icons.py")
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Host "2/5 Building React/Tailwind frontend..." -ForegroundColor Cyan
Push-Location frontend
npm run build
if ($LASTEXITCODE -ne 0) { Pop-Location; exit $LASTEXITCODE }
Pop-Location

Write-Host "3/5 Ensuring PyInstaller is installed in .venv..." -ForegroundColor Cyan
if (-not (Test-Path ".venv\Scripts\pyinstaller.exe")) {
    .\.venv\Scripts\pip.exe install pyinstaller --quiet
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

Write-Host "4/5 Building fast-boot SideKick (--onedir)..." -ForegroundColor Cyan
.\.venv\Scripts\pyinstaller.exe --noconfirm --clean sidekick.spec
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$BuiltDir = Join-Path $PcDir "dist\SideKick"
$AppDir = Join-Path $RepoRoot "SideKick-app"
robocopy $BuiltDir $AppDir /MIR /R:3 /W:1 /NFL /NDL /NJH /NJS /NC /NS
if ($LASTEXITCODE -ge 8) {
    Write-Host "robocopy failed with code $LASTEXITCODE" -ForegroundColor Red
    exit 1
}

Write-Host "5/5 Compiling native SideKick.exe launcher stub with embedded icon..." -ForegroundColor Cyan
$Csc = "C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
$LauncherOut = Join-Path $RepoRoot "SideKick.exe"
$IconPath = Join-Path $PcDir "assets\sidekick.ico"
$StubPath = Join-Path $PcDir "launcher_stub.cs"
& $Csc /nologo /target:winexe /optimize+ "/win32icon:$IconPath" "/out:$LauncherOut" $StubPath
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# Refresh Windows Explorer shell icon cache so File Manager immediately displays the new icon.
try {
    Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
public static class ShellRefresh {
    [DllImport("shell32.dll")]
    public static extern void SHChangeNotify(int wEventId, uint uFlags, IntPtr dwItem1, IntPtr dwItem2);
}
"@ -ErrorAction SilentlyContinue
    [ShellRefresh]::SHChangeNotify(0x08000000, 0, [IntPtr]::Zero, [IntPtr]::Zero)
} catch {}
Start-Process -FilePath "ie4uinit.exe" -ArgumentList "-show" -WindowStyle Hidden -ErrorAction SilentlyContinue

Write-Host "Executable ready: $LauncherOut (fast-boot app dir: $AppDir)" -ForegroundColor Green
