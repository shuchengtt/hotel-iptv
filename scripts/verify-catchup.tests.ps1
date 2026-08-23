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
foreach ($invalidApiBase in @(
    "http://127.0.0.1:8080/api",
    "http://127.0.0.1:8080/?query=1",
    "http://127.0.0.1:8080/#fragment",
    "http://user@127.0.0.1:8080",
    'http://127.0.0.1:8080" --output C:\pwned',
    "http://127.0.0.1:8080`ncontrol",
    "ftp://127.0.0.1:8080"
)) {
    Assert-True (-not (Test-LocalApiBaseUri -ApiBaseUrl $invalidApiBase)) "Non-origin API base '$invalidApiBase' must be rejected."
}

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

function New-TestMutex {
    $mutex = [pscustomobject]@{ Released = $false }
    $mutex | Add-Member -MemberType ScriptMethod -Name WaitOne -Value { param($timeout) $true }
    $mutex | Add-Member -MemberType ScriptMethod -Name ReleaseMutex -Value { $this.Released = $true }
    $mutex | Add-Member -MemberType ScriptMethod -Name Dispose -Value { }
    return $mutex
}

$watcherMutex = New-TestMutex
$composeEvents = [System.Collections.Generic.List[string]]::new()
$watcherChecks = [System.Collections.Generic.List[string]]::new()
Assert-Throws {
    Invoke-FullRecordingLifecycle -WorkspaceRoot $root -WatcherRunningAction { $null = $watcherChecks.Add("check"); $true } -AssertBaselineAction { $composeEvents.Add("baseline") } -StartProfileAction { $composeEvents.Add("up") } -WaitProfileAction { $composeEvents.Add("wait") } -RecordingChecksAction { $composeEvents.Add("checks") } -StopProfileAction { $composeEvents.Add("stop") } -MutexFactoryAction { param($name) $watcherMutex }
} "A running watcher must fail Full verification."
Assert-True ($composeEvents.Count -eq 0) "A running watcher must prevent all compose changes."
Assert-True ($watcherChecks.Count -eq 1) "Full verification must reject a watcher before baseline checks."
Assert-True $watcherMutex.Released "Watcher mutex must release when Full verification rejects a watcher."

$partialMutex = New-TestMutex
$partialEvents = [System.Collections.Generic.List[string]]::new()
$partialWatcherChecks = [System.Collections.Generic.List[string]]::new()
Assert-Throws {
    Invoke-FullRecordingLifecycle -WorkspaceRoot $root -WatcherRunningAction { $null = $partialWatcherChecks.Add("check"); $false } -AssertBaselineAction { $partialEvents.Add("baseline") } -StartProfileAction { $partialEvents.Add("up"); throw "partial up" } -WaitProfileAction { $partialEvents.Add("wait") } -RecordingChecksAction { $partialEvents.Add("checks") } -StopProfileAction { $partialEvents.Add("stop") } -MutexFactoryAction { param($name) $partialMutex }
} "A partial compose up failure must surface."
Assert-True (($partialEvents -join ",") -eq "baseline,up,stop") "Partial compose up must trigger only owned recording-service cleanup."
Assert-True ($partialWatcherChecks.Count -eq 2) "Full verification must recheck the watcher immediately before profile start."
Assert-True $partialMutex.Released "Watcher mutex must release after partial compose cleanup."

Write-Host "verify-catchup tests passed"
