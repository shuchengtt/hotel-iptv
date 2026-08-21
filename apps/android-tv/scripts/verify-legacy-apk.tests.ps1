$ErrorActionPreference = 'Stop'

$androidProject = Split-Path -Parent $PSScriptRoot
$verifier = Join-Path $PSScriptRoot 'verify-legacy-apk.ps1'
$missingApk = Join-Path $env:TEMP 'missing-legacy-iptv.apk'
$modernApk = Join-Path $androidProject 'app\build\outputs\apk\debug\app-debug.apk'

function Invoke-Verifier([string]$apkPath) {
    $output = & powershell -NoProfile -ExecutionPolicy Bypass -File $verifier -ApkPath $apkPath 2>&1
    return [PSCustomObject]@{
        ExitCode = $LASTEXITCODE
        Output = ($output | Out-String)
    }
}

function Assert-FailureCode($result, [string]$code) {
    if ($result.ExitCode -eq 0) {
        throw "Expected verifier failure $code but it succeeded"
    }
    if ($result.Output -notmatch [regex]::Escape($code)) {
        throw "Expected verifier output $code, got: $($result.Output)"
    }
}

Remove-Item -LiteralPath $missingApk -Force -ErrorAction SilentlyContinue
Assert-FailureCode (Invoke-Verifier $missingApk) 'APK_NOT_FOUND'

if (-not (Test-Path -LiteralPath $modernApk -PathType Leaf)) {
    Push-Location $androidProject
    try {
        & (Join-Path $androidProject 'gradlew.bat') :app:assembleDebug
        if ($LASTEXITCODE -ne 0) {
            throw 'Could not build modern APK test fixture'
        }
    } finally {
        Pop-Location
    }
}
Assert-FailureCode (Invoke-Verifier $modernApk) 'MIN_SDK_EXPECTED_19'

Write-Output 'VERIFY_LEGACY_APK_TESTS_OK'
