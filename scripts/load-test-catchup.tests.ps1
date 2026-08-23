$ErrorActionPreference = "Stop"

$scriptPath = Join-Path $PSScriptRoot "load-test-catchup.ps1"
. $scriptPath -ImportFunctions

function Assert-True {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw "Assertion failed: $Message" }
}

$info = New-CatchupClientStartInfo -PythonScript "C:\work\catchup_load_test.py" -ApiBaseUrl "http://127.0.0.1:8080" -DeviceId "123e4567-e89b-12d3-a456-426614174000" -TerminalToken "token'&whoami" -ChannelId "123e4567-e89b-12d3-a456-426614174001" -Sessions 1 -DurationSeconds 1 -OutputPath "C:\work\result.json"
$arguments = $info.Arguments
Assert-True (-not ($arguments -match "token'&whoami")) "Terminal token must not be interpolated into process arguments."
Assert-True (-not ($arguments -match "426614174000")) "Device ID must not be interpolated into process arguments."
Assert-True ($info.Environment["IPTV_LOAD_TERMINAL_TOKEN"] -eq "token'&whoami") "Terminal token must be supplied through the child environment."
Assert-True ($info.Environment["IPTV_LOAD_DEVICE_ID"] -eq "123e4567-e89b-12d3-a456-426614174000") "Device ID must be supplied through the child environment."
Assert-True (-not (Test-StrictUuid -Value "123e4567-e89b-12d3-a456-426614174001;whoami")) "Quoted or metacharacter channel IDs must be rejected."
Assert-True (-not (Test-LocalApiBaseUri -ApiBaseUrl 'http://127.0.0.1:8080" --output C:\pwned')) "Quoted API base URLs must be rejected before process creation."

$configs = 1..10 | ForEach-Object { @{ name = "live/$_"; source = "rtsp://mediamtx:8554/live/$_"; sourceOnDemand = $false; rtspTransport = "tcp"; record = $true } }
$runtime = 1..10 | ForEach-Object { @{ name = "live/$_"; sourceReady = $true } }
Assert-True (Test-RecorderPathsReady -RecorderConfigs $configs -RuntimePaths $runtime -MinimumPaths 10) "Ten local, record-enabled, source-ready recorder paths must pass."
$runtime[0].sourceReady = $false
Assert-True (-not (Test-RecorderPathsReady -RecorderConfigs $configs -RuntimePaths $runtime -MinimumPaths 10)) "An unready recorder path must block the combined load test."

Write-Host "load-test-catchup tests passed"
