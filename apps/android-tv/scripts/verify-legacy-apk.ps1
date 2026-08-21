param(
    [Parameter(Mandatory = $true)]
    [string]$ApkPath
)

$ErrorActionPreference = 'Stop'

function Stop-Verification([string]$code, [string]$detail) {
    Write-Output $code
    if ($detail) {
        Write-Output $detail
    }
    exit 1
}

if (-not (Test-Path -LiteralPath $ApkPath -PathType Leaf)) {
    Stop-Verification 'APK_NOT_FOUND' $ApkPath
}
$resolvedApk = (Resolve-Path -LiteralPath $ApkPath).Path
$androidProject = Split-Path -Parent $PSScriptRoot

$sdkCandidates = New-Object System.Collections.Generic.List[string]
if ($env:ANDROID_SDK_ROOT) { $sdkCandidates.Add($env:ANDROID_SDK_ROOT) }
if ($env:ANDROID_HOME) { $sdkCandidates.Add($env:ANDROID_HOME) }
$localProperties = Join-Path $androidProject 'local.properties'
if (Test-Path -LiteralPath $localProperties -PathType Leaf) {
    $sdkLine = Get-Content -LiteralPath $localProperties |
        Where-Object { $_ -match '^sdk\.dir=' } |
        Select-Object -First 1
    if ($sdkLine) {
        $sdkCandidates.Add(($sdkLine -replace '^sdk\.dir=', '').Trim())
    }
}
if ($env:LOCALAPPDATA) {
    $sdkCandidates.Add((Join-Path $env:LOCALAPPDATA 'Android\Sdk'))
}

$buildTools = $null
foreach ($sdkCandidate in ($sdkCandidates | Select-Object -Unique)) {
    $buildToolsRoot = Join-Path $sdkCandidate 'build-tools'
    if (-not (Test-Path -LiteralPath $buildToolsRoot -PathType Container)) {
        continue
    }
    $available = Get-ChildItem -LiteralPath $buildToolsRoot -Directory | Where-Object {
        (Test-Path -LiteralPath (Join-Path $_.FullName 'aapt.exe') -PathType Leaf) -and
        (Test-Path -LiteralPath (Join-Path $_.FullName 'apksigner.bat') -PathType Leaf)
    } | Sort-Object -Property @{ Expression = {
        $parsed = [version]'0.0'
        if ([version]::TryParse($_.Name, [ref]$parsed)) { $parsed } else { [version]'0.0' }
    }} -Descending
    $buildTools = $available | Select-Object -First 1
    if ($buildTools) { break }
}

if (-not $buildTools) {
    Stop-Verification 'ANDROID_BUILD_TOOLS_NOT_FOUND' 'aapt.exe and apksigner.bat are required'
}

$aapt = Join-Path $buildTools.FullName 'aapt.exe'
$apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
$badgingLines = & $aapt dump badging $resolvedApk 2>&1
if ($LASTEXITCODE -ne 0) {
    Stop-Verification 'AAPT_BADGING_FAILED' ($badgingLines | Out-String)
}
$badging = $badgingLines | Out-String

if ($badging -notmatch "(?m)^sdkVersion:'19'\s*$") {
    Stop-Verification 'MIN_SDK_EXPECTED_19' $badging
}
if ($badging -notmatch "(?m)^targetSdkVersion:'28'\s*$") {
    Stop-Verification 'TARGET_SDK_EXPECTED_28' $badging
}
if ($badging -notmatch "package: name='com\.example\.iptv\.legacy'") {
    Stop-Verification 'PACKAGE_EXPECTED_LEGACY' $badging
}
if ($badging -notmatch "launchable-activity: name='com\.example\.iptv\.legacy\.LauncherActivity'") {
    Stop-Verification 'LAUNCHER_ACTIVITY_MISSING' $badging
}
if ($badging -notmatch "leanback-launchable-activity: name='com\.example\.iptv\.legacy\.LauncherActivity'") {
    Stop-Verification 'LEANBACK_LAUNCHER_MISSING' $badging
}
if ($badging -notmatch "uses-feature-not-required: name='android\.software\.leanback'") {
    Stop-Verification 'LEANBACK_MUST_BE_OPTIONAL' $badging
}

$entries = & $aapt list $resolvedApk 2>&1
if ($LASTEXITCODE -ne 0) {
    Stop-Verification 'AAPT_LIST_FAILED' ($entries | Out-String)
}
if ($entries | Where-Object { $_ -match '^lib/' }) {
    Stop-Verification 'NATIVE_LIBRARIES_NOT_ALLOWED' (($entries | Where-Object { $_ -match '^lib/' }) -join "`n")
}

$signatureLines = & $apksigner verify --verbose $resolvedApk 2>&1
if ($LASTEXITCODE -ne 0) {
    Stop-Verification 'APK_SIGNATURE_INVALID' ($signatureLines | Out-String)
}
$signature = $signatureLines | Out-String
if ($signature -notmatch 'Verified using v1 scheme \(JAR signing\): true') {
    Stop-Verification 'V1_SIGNATURE_REQUIRED' $signature
}
if ($signature -notmatch 'Verified using v2 scheme \(APK Signature Scheme v2\): true') {
    Stop-Verification 'V2_SIGNATURE_REQUIRED' $signature
}

$file = Get-Item -LiteralPath $resolvedApk
$hash = (Get-FileHash -LiteralPath $resolvedApk -Algorithm SHA256).Hash.ToLowerInvariant()
Write-Output 'APK_VERIFIED'
Write-Output "APK_PATH=$resolvedApk"
Write-Output "APK_SIZE_BYTES=$($file.Length)"
Write-Output "APK_SHA256=$hash"
Write-Output "BUILD_TOOLS=$($buildTools.Name)"
