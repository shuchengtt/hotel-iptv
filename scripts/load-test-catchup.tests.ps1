$ErrorActionPreference = "Stop"

$scriptPath = Join-Path $PSScriptRoot "load-test-catchup.ps1"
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

Assert-True ($null -ne (Get-Command Wait-CombinedLoadWorkers -ErrorAction SilentlyContinue)) "The combined load wrapper must expose a worker polling helper."

function Start-LoadWorkerFixture {
    param(
        [Parameter(Mandatory)][string]$FixturePath,
        [Parameter(Mandatory)][int]$DelayMilliseconds,
        [int]$ExitCode = 0,
        [string]$ReadyPath
    )

    $arguments = "-NoProfile -ExecutionPolicy Bypass -File `"$FixturePath`" -DelayMilliseconds $DelayMilliseconds"
    if ($ExitCode -ne 0) { $arguments += " -ExitCode $ExitCode" }
    if ($ReadyPath) { $arguments += " -ReadyPath `"$ReadyPath`"" }
    return Start-Process -FilePath powershell.exe -ArgumentList $arguments -PassThru
}

function Wait-ForFixtureReady {
    param([Parameter(Mandatory)][string]$ReadyPath)

    $deadline = [DateTimeOffset]::UtcNow.AddSeconds(10)
    while (-not (Test-Path -LiteralPath $ReadyPath -PathType Leaf)) {
        if ([DateTimeOffset]::UtcNow -ge $deadline) { throw "Timed out waiting for fixture readiness: $ReadyPath" }
        Start-Sleep -Milliseconds 25
    }
}

$fixtureDirectory = Join-Path $PSScriptRoot "test-fixtures"
$successFixture = Join-Path $fixtureDirectory "load-worker-success.fixture.ps1"
$failureFixture = Join-Path $fixtureDirectory "load-worker-failure.fixture.ps1"
Assert-True (Test-Path -LiteralPath $successFixture -PathType Leaf) "The successful worker fixture must exist."
Assert-True (Test-Path -LiteralPath $failureFixture -PathType Leaf) "The failing worker fixture must exist."

$failingWorker = $null
$ownedPeer = $null
$unownedWorker = $null
$readyPath = Join-Path ([System.IO.Path]::GetTempPath()) ("iptv-load-worker-ready-" + [guid]::NewGuid().ToString("N") + ".txt")
try {
    $failingWorker = Start-LoadWorkerFixture -FixturePath $failureFixture -DelayMilliseconds 500 -ExitCode 7 -ReadyPath $readyPath
    Wait-ForFixtureReady -ReadyPath $readyPath
    $ownedPeer = Start-LoadWorkerFixture -FixturePath $successFixture -DelayMilliseconds 10000
    $unownedWorker = Start-LoadWorkerFixture -FixturePath $successFixture -DelayMilliseconds 10000
    $startedAt = [DateTimeOffset]::UtcNow
    $failedFast = Wait-CombinedLoadWorkers -RtspProcess $failingWorker -CatchupProcess $ownedPeer -PollSeconds 1 -TelemetryAction {} -SleepAction { param($seconds) Start-Sleep -Milliseconds 25 }
    $elapsed = ([DateTimeOffset]::UtcNow - $startedAt).TotalSeconds
    Assert-True (-not $failedFast) "A nonzero owned worker must fail the combined run."
    $ownedPeer.WaitForExit(1000) | Out-Null
    Assert-True $ownedPeer.HasExited "A failing worker must immediately stop its owned peer."
    Assert-True (-not $unownedWorker.HasExited) "A failing worker must not stop an unowned process."
    Assert-True ($elapsed -lt 2) "A failing worker must not wait for the peer's full duration."
} finally {
    foreach ($process in @($failingWorker, $ownedPeer, $unownedWorker)) {
        if ($null -ne $process -and -not $process.HasExited) { Stop-Process -Id $process.Id -Force }
    }
    if (Test-Path -LiteralPath $readyPath -PathType Leaf) { Remove-Item -LiteralPath $readyPath -Force }
}

$successfulEarlyWorker = $null
$laterFailingWorker = $null
try {
    $successfulEarlyWorker = Start-LoadWorkerFixture -FixturePath $successFixture -DelayMilliseconds 50
    $laterFailingWorker = Start-LoadWorkerFixture -FixturePath $failureFixture -DelayMilliseconds 300 -ExitCode 9
    $startedAt = [DateTimeOffset]::UtcNow
    $laterFailure = Wait-CombinedLoadWorkers -RtspProcess $successfulEarlyWorker -CatchupProcess $laterFailingWorker -PollSeconds 1 -TelemetryAction {} -SleepAction { param($seconds) Start-Sleep -Milliseconds 25 }
    $elapsed = ([DateTimeOffset]::UtcNow - $startedAt).TotalSeconds
    Assert-True (-not $laterFailure) "A later nonzero worker must fail the combined run after its successful peer exits."
    Assert-True ($successfulEarlyWorker.ExitCode -eq 0) "An early successful worker must be allowed to exit normally."
    Assert-True ($elapsed -ge 0.2) "An early successful worker must wait for the other owned worker."
} finally {
    foreach ($process in @($successfulEarlyWorker, $laterFailingWorker)) {
        if ($null -ne $process -and -not $process.HasExited) { Stop-Process -Id $process.Id -Force }
    }
}

$info = New-CatchupClientStartInfo -PythonScript "C:\work\catchup_load_test.py" -ApiBaseUrl "http://127.0.0.1:8080" -DeviceId "123e4567-e89b-12d3-a456-426614174000" -TerminalToken "token'&whoami" -ChannelId "123e4567-e89b-12d3-a456-426614174001" -Sessions 1 -DurationSeconds 1 -OutputPath "C:\work\result.json"
$arguments = $info.Arguments
Assert-True (-not ($arguments -match "token'&whoami")) "Terminal token must not be interpolated into process arguments."
Assert-True (-not ($arguments -match "426614174000")) "Device ID must not be interpolated into process arguments."
Assert-True (-not ($arguments -match "127\.0\.0\.1")) "API base URL must not be interpolated into process arguments."
Assert-True ($info.Environment["IPTV_LOAD_TERMINAL_TOKEN"] -eq "token'&whoami") "Terminal token must be supplied through the child environment."
Assert-True ($info.Environment["IPTV_LOAD_DEVICE_ID"] -eq "123e4567-e89b-12d3-a456-426614174000") "Device ID must be supplied through the child environment."
Assert-True ($info.Environment["IPTV_API_BASE_URL"] -eq "http://127.0.0.1:8080") "API base URL must be supplied through the child environment."
Assert-True (-not (Test-StrictUuid -Value "123e4567-e89b-12d3-a456-426614174001;whoami")) "Quoted or metacharacter channel IDs must be rejected."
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
Assert-Throws {
    New-CatchupClientStartInfo -PythonScript "C:\work\catchup_load_test.py" -ApiBaseUrl 'http://127.0.0.1:8080" --output C:\pwned' -DeviceId "123e4567-e89b-12d3-a456-426614174000" -TerminalToken "token" -ChannelId "123e4567-e89b-12d3-a456-426614174001" -Sessions 1 -DurationSeconds 1 -OutputPath "C:\work\result.json"
} "A malicious API base URL must prevent child process construction."

$configs = 1..10 | ForEach-Object { @{ name = "live/$_"; source = "rtsp://mediamtx:8554/live/$_"; sourceOnDemand = $false; rtspTransport = "tcp"; record = $true } }
$runtime = 1..10 | ForEach-Object { @{ name = "live/$_"; sourceReady = $true } }
Assert-True (Test-RecorderPathsReady -RecorderConfigs $configs -RuntimePaths $runtime -MinimumPaths 10) "Ten local, record-enabled, source-ready recorder paths must pass."
$runtime[0].sourceReady = $false
Assert-True (-not (Test-RecorderPathsReady -RecorderConfigs $configs -RuntimePaths $runtime -MinimumPaths 10)) "An unready recorder path must block the combined load test."

Write-Host "load-test-catchup tests passed"
