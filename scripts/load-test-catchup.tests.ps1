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
