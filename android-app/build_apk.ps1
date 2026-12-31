$ErrorActionPreference = "Stop"
$AppDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent $AppDir
Set-Location $AppDir

$env:JAVA_HOME = "D:\antigravityprojects\toolchain\jdk\jdk-17.0.21.1+2"
$env:ANDROID_HOME = "D:\antigravityprojects\toolchain\sdk"
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:GRADLE_USER_HOME = "D:\antigravityprojects\toolchain\gradle-home"
$env:ANDROID_USER_HOME = "D:\antigravityprojects\toolchain\android-home"
New-Item -ItemType Directory -Path $env:ANDROID_USER_HOME -Force | Out-Null
# Keep PATH free of directories with spaces so Gradle's test executor JVM launches cleanly on Windows.
$env:PATH = "$env:JAVA_HOME\bin;$env:SystemRoot\System32;$env:SystemRoot;$env:SystemRoot\System32\Wbem"

$Gradle = "D:\antigravityprojects\toolchain\gradle\gradle-8.14.3\bin\gradle.bat"
& $Gradle testDebugUnitTest assembleRelease --no-daemon
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$GradleFile = Get-Content (Join-Path $AppDir "app\build.gradle.kts") -Raw
$VersionCode = [int]([regex]::Match($GradleFile, 'versionCode\s*=\s*(\d+)').Groups[1].Value)
$VersionName = [regex]::Match($GradleFile, 'versionName\s*=\s*"([^"]+)"').Groups[1].Value
$ApkName = "SideKick-v$VersionName.apk"

$ReleaseApk = Join-Path $AppDir "app\build\outputs\apk\release\app-release.apk"
$DestApk = Join-Path $RepoRoot $ApkName
Copy-Item -Path $ReleaseApk -Destination $DestApk -Force

# Automatically remove older SideKick-v*.apk files so they never pile up.
Get-ChildItem -Path $RepoRoot -Filter "SideKick-v*.apk" | Where-Object { $_.Name -ne $ApkName } | ForEach-Object {
    Remove-Item -Path $_.FullName -Force -ErrorAction SilentlyContinue
}

$Sha256 = (Get-FileHash -Path $DestApk -Algorithm SHA256).Hash.ToLower()
$Meta = [ordered]@{
    version_code = $VersionCode
    version_name = $VersionName
    filename = $ApkName
    sha256 = $Sha256
    notes = "No-approval messaging, AI screen-reading UI agent (checks recent chats first on all social apps), and auto-pruning old APKs."
} | ConvertTo-Json -Depth 2
[System.IO.File]::WriteAllText((Join-Path $RepoRoot "SideKick-update.json"), $Meta, (New-Object System.Text.UTF8Encoding($false)))

Write-Host "APK built: $DestApk (sha256=$Sha256)" -ForegroundColor Green
