# Builds the APK, restores the accessibility screenshot attributes that the
# bundled AAPT2 drops, then aligns and signs the result.
#
# A plain `gradlew assembleDebug` produces an APK whose
# res/xml/overlay_service.xml is missing android:canTakeScreenshot and
# android:isAccessibilityTool, so AccessibilityService.takeScreenshot() throws
# SecurityException and capture mode can only fall back to root. This script
# writes that one file directly (see tools/inject_accessibility_xml.py).
#
# Usage:
#   powershell -ExecutionPolicy Bypass -File tools\package.ps1
#   powershell -ExecutionPolicy Bypass -File tools\package.ps1 -Out C:\path\app.apk

param(
    [string]$Out = (Join-Path (Split-Path $PSScriptRoot -Parent) '..\TransparentScreensaver-5.3.apk'),
    [string]$Sdk = "$env:LOCALAPPDATA\Android\Sdk"
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent

Push-Location $root
try {
    .\gradlew.bat --no-daemon assembleDebug
    if ($LASTEXITCODE -ne 0) { throw "Gradle build failed" }
} finally {
    Pop-Location
}

$apk = Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk'
$rtxtPath = Join-Path $root 'app\build\intermediates\runtime_symbol_list\debug\processDebugResources\R.txt'
if (-not (Test-Path $apk)) { throw "APK not found: $apk" }
if (-not (Test-Path $rtxtPath)) { throw "R.txt not found: $rtxtPath" }

$rtxt = Get-Content $rtxtPath -Raw
$desc = ([regex]'int string a11y_description (0x[0-9a-fA-F]+)').Match($rtxt).Groups[1].Value
$summary = ([regex]'int string a11y_summary (0x[0-9a-fA-F]+)').Match($rtxt).Groups[1].Value
if (-not $desc -or -not $summary) { throw "Could not read the accessibility string ids from R.txt" }

$buildTools = Get-ChildItem (Join-Path $Sdk 'build-tools') -Directory |
    Where-Object { Test-Path (Join-Path $_.FullName 'apksigner.bat') } |
    Sort-Object { [version]$_.Name } -Descending |
    Select-Object -First 1
if (-not $buildTools) { throw "No build-tools with apksigner found under $Sdk" }

$tmp = Join-Path $env:TEMP ("transparent-screensaver-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory $tmp | Out-Null
try {
    $injected = Join-Path $tmp 'injected.apk'
    $aligned = Join-Path $tmp 'aligned.apk'

    python (Join-Path $PSScriptRoot 'inject_accessibility_xml.py') $apk $injected $desc $summary
    if ($LASTEXITCODE -ne 0) { throw "XML injection failed" }

    & (Join-Path $buildTools.FullName 'zipalign.exe') -p -f 4 $injected $aligned
    if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

    & (Join-Path $buildTools.FullName 'apksigner.bat') sign `
        --ks "$env:USERPROFILE\.android\debug.keystore" `
        --ks-key-alias androiddebugkey `
        --ks-pass pass:android `
        --key-pass pass:android `
        --v1-signing-enabled true `
        --v2-signing-enabled true `
        $aligned
    if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

    Copy-Item $aligned $Out -Force
    Write-Host "Wrote $Out"
} finally {
    Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
}
