$ErrorActionPreference = "Stop"

$scriptPath = Join-Path $PSScriptRoot "verify-catchup.ps1"
if (-not (Test-Path -LiteralPath $scriptPath -PathType Leaf)) {
    throw "Catch-up verifier should exist before its behavior can be tested."
}

. $scriptPath -ImportFunctions

function Assert-True {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw "Assertion failed: $Message" }
}

Assert-True (Test-LocalApiBaseUri -ApiBaseUrl "http://127.0.0.1:8080") "Loopback API URLs must be accepted."
Assert-True (Test-LocalApiBaseUri -ApiBaseUrl "http://192.168.1.20:8080") "Private LAN API URLs must be accepted."
Assert-True (-not (Test-LocalApiBaseUri -ApiBaseUrl "https://example.com")) "Public API URLs must be rejected."

$issues = @(Get-RecorderPathIssues -PublishedPaths @("live/news") -RecorderConfigs @(
    @{ name = "live/news"; source = "rtsp://mediamtx:8554/live/news"; sourceOnDemand = $false; rtspTransport = "tcp"; record = $true }
))
Assert-True ($issues.Count -eq 0) "A configured published path with local RTSP/TCP source must pass."

$wrongSource = @(Get-RecorderPathIssues -PublishedPaths @("live/news") -RecorderConfigs @(
    @{ name = "live/news"; source = "rtsp://upstream.example/live/news"; sourceOnDemand = $false; rtspTransport = "udp"; record = $true }
))
Assert-True ($wrongSource.Count -ge 1) "A non-local or non-TCP recorder source must be reported."

Write-Host "verify-catchup tests passed"
