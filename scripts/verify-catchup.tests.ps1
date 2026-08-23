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

function Assert-Throws {
    param([scriptblock]$Action, [string]$Message)
    $threw = $false
    try { & $Action } catch { $threw = $true }
    Assert-True $threw $Message
}

Assert-True (Test-LocalApiBaseUri -ApiBaseUrl "http://127.0.0.1:8080") "Loopback API URLs must be accepted."
Assert-True (Test-LocalApiBaseUri -ApiBaseUrl "http://192.168.1.20:8080") "Private LAN API URLs must be accepted."
Assert-True (-not (Test-LocalApiBaseUri -ApiBaseUrl "https://example.com")) "Public API URLs must be rejected."

$issues = @(Get-RecorderPathIssues -PublishedPaths @("live/news") -RecorderConfigs @(
    @{ name = "live/news"; source = "rtsp://mediamtx:8554/live/news"; sourceOnDemand = $false; rtspTransport = "tcp"; record = $true }
 ) -RuntimePaths @(
    @{ name = "live/news"; sourceReady = $true }
))
Assert-True ($issues.Count -eq 0) "A configured published path with local RTSP/TCP source must pass."

$wrongSource = @(Get-RecorderPathIssues -PublishedPaths @("live/news") -RecorderConfigs @(
    @{ name = "live/news"; source = "rtsp://upstream.example/live/news"; sourceOnDemand = $false; rtspTransport = "udp"; record = $true }
 ) -RuntimePaths @(
    @{ name = "live/news"; sourceReady = $false }
))
Assert-True ($wrongSource.Count -ge 1) "A non-local or non-TCP recorder source must be reported."

$recordingDisabled = @(Get-RecorderPathIssues -PublishedPaths @("live/news") -RecorderConfigs @(
    @{ name = "live/news"; source = "rtsp://mediamtx:8554/live/news"; sourceOnDemand = $false; rtspTransport = "tcp"; record = $false }
 ) -RuntimePaths @(
    @{ name = "live/news"; sourceReady = $true }
))
Assert-True ($recordingDisabled.Count -ge 1) "A dynamically configured recorder path must have record:true."

$newer = @(Get-StrictlyNewerFinalizedPaths -Before @{ "live/news" = "2026-08-24T00:00:00Z" } -After @{ "live/news" = "2026-08-24T00:01:00Z" })
Assert-True ($newer -contains "live/news") "A later finalized segment must be detected."
Assert-True (-not (Test-StrictUuid -Value "123e4567-e89b-12d3-a456-426614174001;whoami")) "Channel identifiers with shell metacharacters must be rejected."

$events = [System.Collections.Generic.List[string]]::new()
Assert-Throws {
    Invoke-DisableWithRestoration -DisableAction { $events.Add("disable"); throw "disable failed" } -EnableAction { $events.Add("enable") } -VerifyRestorationAction { $events.Add("verified") }
} "A disable failure must still surface."
Assert-True (($events -join ",") -eq "disable,enable,verified") "Restoration and its verification must run even when disable fails."

Write-Host "verify-catchup tests passed"
