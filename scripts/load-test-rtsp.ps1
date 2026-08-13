param(
    [ValidateRange(1, 1000)][int]$ReaderCount = 100,
    [ValidateRange(1, 86400)][int]$DurationSeconds = 30,
    [ValidateRange(5, 600)][int]$StartupTimeoutSeconds = 90,
    [ValidateRange(0, 100)][int]$MaxSupplementalReaders = 10
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    docker info *> $null
    if ($LASTEXITCODE -ne 0) { throw "Docker Desktop 未启动或不可用。" }
    # rtsp-load-test has only an image and no build section, so this never builds.
    docker compose --profile tools run --rm --no-deps rtsp-load-test `
        --reader-count $ReaderCount `
        --duration-seconds $DurationSeconds `
        --startup-timeout-seconds $StartupTimeoutSeconds `
        --max-supplemental-readers $MaxSupplementalReaders
    if ($LASTEXITCODE -ne 0) { throw "RTSP 会话压测未达到验收条件。" }
} finally {
    Pop-Location
}
