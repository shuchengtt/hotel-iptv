[CmdletBinding()]
param(
    [switch]$ImportFunctions,
    [switch]$DryRun,
    [string]$ApiBaseUrl = "http://127.0.0.1:8080",
    [string]$DeviceId = $env:IPTV_LOAD_DEVICE_ID,
    [string]$TerminalToken = $env:IPTV_LOAD_TERMINAL_TOKEN,
    [string]$ChannelId,
    [ValidateRange(1, 100)][int]$LiveSessions = 100,
    [ValidateRange(1, 20)][int]$CatchupSessions = 20,
    [ValidateRange(1, 30)][int]$DurationMinutes = 30,
    [ValidateRange(1, 10)][int]$MinimumRecorderPaths = 10,
    [ValidateRange(5, 60)][int]$MetricsIntervalSeconds = 5,
    [string]$ReportPath
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$runtimeDirectory = Join-Path $root ".runtime"

function Test-StrictUuid {
    param([string]$Value)
    $parsed = [guid]::Empty
    return -not [string]::IsNullOrWhiteSpace($Value) -and [guid]::TryParseExact($Value, "D", [ref]$parsed)
}

function Test-LocalApiBaseUri {
    param([string]$ApiBaseUrl)
    try { $uri = [uri]$ApiBaseUrl } catch { return $false }
    if ($ApiBaseUrl -match '[\x00-\x1F]' -or $ApiBaseUrl.Contains('"') -or $ApiBaseUrl.Contains("'") -or $uri.Scheme -notin @("http", "https") -or [string]::IsNullOrWhiteSpace($uri.Host) -or $uri.UserInfo -or $uri.Query -or $uri.Fragment -or $uri.AbsolutePath -notin @("", "/")) { return $false }
    if ($uri.Host -ieq "localhost") { return $true }
    $address = $null
    if (-not [System.Net.IPAddress]::TryParse($uri.Host, [ref]$address)) { return $false }
    if ([System.Net.IPAddress]::IsLoopback($address) -or $address.IsIPv6LinkLocal) { return $true }
    $bytes = $address.GetAddressBytes()
    return $bytes.Length -eq 4 -and ($bytes[0] -eq 10 -or ($bytes[0] -eq 172 -and $bytes[1] -ge 16 -and $bytes[1] -le 31) -or ($bytes[0] -eq 192 -and $bytes[1] -eq 168))
}

function Get-JsonLines {
    param([string[]]$Lines)
    return @($Lines | Where-Object { $_.Trim() } | ForEach-Object { try { $_ | ConvertFrom-Json } catch { [pscustomobject]@{ raw = $_; parse_error = $_.Exception.Message } } })
}

function Get-ObjectValue {
    param($Object, [string]$Name)
    if ($Object -is [hashtable]) { return $Object[$Name] }
    $property = $Object.PSObject.Properties[$Name]
    if ($null -eq $property) { return $null }
    return $property.Value
}

function Test-RecorderPathsReady {
    param($RecorderConfigs, $RuntimePaths, [int]$MinimumPaths)
    $ready = 0
    $runtimeByName = @{}
    foreach ($runtime in @($RuntimePaths)) {
        $name = Get-ObjectValue $runtime "name"
        if ($name) { $runtimeByName[$name] = $runtime }
    }
    foreach ($config in @($RecorderConfigs)) {
        $name = Get-ObjectValue $config "name"
        if (-not $name) { continue }
        $runtime = $runtimeByName[$name]
        if ((Get-ObjectValue $config "source") -eq "rtsp://mediamtx:8554/$name" -and (Get-ObjectValue $config "rtspTransport") -ieq "tcp" -and (Get-ObjectValue $config "sourceOnDemand") -eq $false -and (Get-ObjectValue $config "record") -eq $true -and $null -ne $runtime -and (Get-ObjectValue $runtime "sourceReady") -eq $true) { $ready++ }
    }
    return $ready -ge $MinimumPaths
}

function Get-RecorderState {
    $code = "import json,urllib.request; base='http://recorder-mediamtx:9997/v3'; result={}; [result.update({name:json.load(urllib.request.urlopen(base+path,timeout=5)).get('items',[])}) for name,path in [('configs','/config/paths/list'),('runtime','/paths/list')]]; print(json.dumps(result))"
    $arguments = @("compose", "-f", "compose.yaml", "-f", "compose.recording.yaml", "--profile", "recording", "exec", "-T", "recording-manager", "python", "-c", $code)
    $output = @(& docker @arguments)
    if ($LASTEXITCODE -ne 0) { throw "Unable to query recorder configuration and runtime state through the recording profile network." }
    $payload = ($output -join "`n") | ConvertFrom-Json
    return [pscustomobject]@{ Configs = @(Get-ObjectValue $payload "configs"); Runtime = @(Get-ObjectValue $payload "runtime") }
}

function Get-MediaMtxCounts {
    $code = "import json,urllib.request; urls={'main_paths':'http://mediamtx:9997/v3/paths/list','main_sessions':'http://mediamtx:9997/v3/rtspsessions/list'}; result={}; [result.update({name:len(json.load(urllib.request.urlopen(url,timeout=5)).get('items',[])}) for name,url in urls.items()]; print(json.dumps(result))"
    $output = @(& docker compose exec -T api python -c $code)
    if ($LASTEXITCODE -ne 0) { return [pscustomobject]@{ error = "Main MediaMTX query failed" } }
    return ($output -join "`n") | ConvertFrom-Json
}

function New-CatchupClientStartInfo {
    param([string]$PythonScript, [string]$ApiBaseUrl, [string]$DeviceId, [string]$TerminalToken, [string]$ChannelId, [int]$Sessions, [int]$DurationSeconds, [string]$OutputPath)
    if (-not (Test-StrictUuid -Value $DeviceId) -or -not (Test-StrictUuid -Value $ChannelId) -or -not (Test-LocalApiBaseUri -ApiBaseUrl $ApiBaseUrl)) { throw "DeviceId and ChannelId must be UUIDs and ApiBaseUrl must be local." }
    $info = [System.Diagnostics.ProcessStartInfo]::new("python.exe")
    $info.UseShellExecute = $false
    $info.Arguments = ('"{0}" --channel-id {1} --sessions {2} --duration-seconds {3} --output "{4}"' -f $PythonScript.Replace('"', '""'), $ChannelId, $Sessions, $DurationSeconds, $OutputPath.Replace('"', '""'))
    $info.Environment["IPTV_LOAD_DEVICE_ID"] = $DeviceId
    $info.Environment["IPTV_LOAD_TERMINAL_TOKEN"] = $TerminalToken
    $info.Environment["IPTV_API_BASE_URL"] = $ApiBaseUrl
    return $info
}

function Get-DiskCounters {
    try {
        $counters = Get-Counter -Counter "\PhysicalDisk(*)\Disk Read Bytes/sec", "\PhysicalDisk(*)\Disk Write Bytes/sec" -ErrorAction Stop
        return @($counters.CounterSamples | ForEach-Object { [pscustomobject]@{ path = $_.Path; value = $_.CookedValue } })
    } catch { return [pscustomobject]@{ unavailable = $_.Exception.Message } }
}

function Get-TelemetrySnapshot {
    $stats = Get-JsonLines -Lines @(& docker stats --no-stream --format '{{json .}}')
    $recorder = Get-RecorderState
    return [ordered]@{
        captured_at = [DateTimeOffset]::UtcNow.ToString("o")
        mediamtx = Get-MediaMtxCounts
        recorder_paths_configured = @($recorder.Configs).Count
        recorder_paths_runtime = @($recorder.Runtime).Count
        docker_stats = $stats
        disk_counters = Get-DiskCounters
    }
}

function Stop-OwnedProcess {
    param($Process)
    if ($null -eq $Process) { return }
    try {
        if (-not $Process.HasExited) { Stop-Process -Id $Process.Id -ErrorAction Stop }
    } catch [System.Management.Automation.ItemNotFoundException] { }
}

function Wait-CombinedLoadWorkers {
    param(
        [Parameter(Mandatory)] [System.Diagnostics.Process]$RtspProcess,
        [Parameter(Mandatory)] [System.Diagnostics.Process]$CatchupProcess,
        [ValidateRange(1, 60)] [int]$PollSeconds,
        [Parameter(Mandatory)] [scriptblock]$TelemetryAction,
        [scriptblock]$SleepAction,
        [scriptblock]$StopProcessAction
    )

    if ($null -eq $SleepAction) { $SleepAction = { param($seconds) Start-Sleep -Seconds $seconds } }
    if ($null -eq $StopProcessAction) { $StopProcessAction = { param($process) Stop-OwnedProcess -Process $process } }

    do {
        $rtspExited = $RtspProcess.HasExited
        $catchupExited = $CatchupProcess.HasExited
        if ($rtspExited -and $RtspProcess.ExitCode -ne 0) {
            if (-not $catchupExited) { & $StopProcessAction $CatchupProcess }
            return $false
        }
        if ($catchupExited -and $CatchupProcess.ExitCode -ne 0) {
            if (-not $rtspExited) { & $StopProcessAction $RtspProcess }
            return $false
        }
        if ($rtspExited -and $catchupExited) { return $true }

        & $TelemetryAction
        & $SleepAction $PollSeconds
    } while ($true)
}

if ($ImportFunctions) { return }

Push-Location $root
try {
    $pythonScript = Join-Path $PSScriptRoot "catchup_load_test.py"
    $rtspScript = Join-Path $PSScriptRoot "load-test-rtsp.ps1"
    if (-not (Test-Path -LiteralPath $pythonScript -PathType Leaf) -or -not (Test-Path -LiteralPath $rtspScript -PathType Leaf)) { throw "Required load-test scripts are missing." }
    if ($DryRun) {
        python $pythonScript --help *> $null
        if ($LASTEXITCODE -ne 0) { throw "Catch-up load client help check failed." }
        [ordered]@{ mode = "dry-run"; runtime_commands_started = $false; live_sessions = $LiveSessions; catchup_sessions = $CatchupSessions; duration_minutes = $DurationMinutes; minimum_recorder_paths = $MinimumRecorderPaths } | ConvertTo-Json
        exit 0
    }
    if (-not (Test-StrictUuid -Value $DeviceId) -or -not (Test-StrictUuid -Value $ChannelId) -or [string]::IsNullOrWhiteSpace($TerminalToken)) { throw "DeviceId and ChannelId must be UUIDs and TerminalToken is required outside -DryRun." }
    docker info *> $null
    if ($LASTEXITCODE -ne 0) { throw "Docker Desktop is not available." }
    $initialRecorder = Get-RecorderState
    if (-not (Test-RecorderPathsReady -RecorderConfigs $initialRecorder.Configs -RuntimePaths $initialRecorder.Runtime -MinimumPaths $MinimumRecorderPaths)) { throw "Recorder has fewer than $MinimumRecorderPaths local RTSP/TCP, record-enabled, source-ready paths." }

    [System.IO.Directory]::CreateDirectory($runtimeDirectory) | Out-Null
    $runId = [guid]::NewGuid().ToString("N")
    if (-not $ReportPath) { $ReportPath = Join-Path $runtimeDirectory "catchup-combined-$runId.json" }
    $clientReport = Join-Path $runtimeDirectory "catchup-client-$runId.json"
    $containerName = "iptv-catchup-rtsp-$runId"
    $durationSeconds = $DurationMinutes * 60
    $startedAt = [DateTimeOffset]::UtcNow
    $metrics = [System.Collections.Generic.List[object]]::new()
    $rtspProcess = $null
    $catchupProcess = $null
    $report = $null
    try {
        $rtspArguments = "-NoProfile -ExecutionPolicy Bypass -File `"$rtspScript`" -ReaderCount $LiveSessions -DurationSeconds $durationSeconds -ContainerName $containerName"
        $rtspProcess = Start-Process -FilePath powershell.exe -ArgumentList $rtspArguments -WorkingDirectory $root -PassThru
        $catchupInfo = New-CatchupClientStartInfo -PythonScript $pythonScript -ApiBaseUrl $ApiBaseUrl -DeviceId $DeviceId -TerminalToken $TerminalToken -ChannelId $ChannelId -Sessions $CatchupSessions -DurationSeconds $durationSeconds -OutputPath $clientReport
        $catchupInfo.WorkingDirectory = $root
        $catchupProcess = [System.Diagnostics.Process]::Start($catchupInfo)
        $workersSucceeded = Wait-CombinedLoadWorkers -RtspProcess $rtspProcess -CatchupProcess $catchupProcess -PollSeconds $MetricsIntervalSeconds -TelemetryAction {
            $metrics.Add([pscustomobject](Get-TelemetrySnapshot))
        }
        if (-not $workersSucceeded) { Write-Error "A combined load worker exited with a nonzero code." }
    } finally {
        Stop-OwnedProcess $catchupProcess
        Stop-OwnedProcess $rtspProcess
        if ($containerName) { & docker rm -f $containerName *> $null }
        $report = [ordered]@{
            started_at = $startedAt.ToString("o")
            completed_at = [DateTimeOffset]::UtcNow.ToString("o")
            live_sessions_requested = $LiveSessions
            catchup_sessions_requested = $CatchupSessions
            duration_minutes = $DurationMinutes
            minimum_recorder_paths = $MinimumRecorderPaths
            owned_rtsp_container = $containerName
            rtsp_exit_code = if ($null -eq $rtspProcess) { $null } elseif ($rtspProcess.HasExited) { $rtspProcess.ExitCode } else { $null }
            catchup_exit_code = if ($null -eq $catchupProcess) { $null } elseif ($catchupProcess.HasExited) { $catchupProcess.ExitCode } else { $null }
            api_nginx_errors = @(& docker compose logs --since $startedAt.ToString("o") api nginx 2>&1 | Where-Object { $_ -match '(?i)(error|exception|\s5\d\d\s)' })
            metrics = @($metrics)
        }
        if (Test-Path -LiteralPath $clientReport -PathType Leaf) { $report.catchup_client = Get-Content -LiteralPath $clientReport -Raw | ConvertFrom-Json }
        $report | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath $ReportPath -Encoding UTF8
    }
    Get-Content -LiteralPath $ReportPath -Raw
    if ($report.rtsp_exit_code -ne 0 -or $report.catchup_exit_code -ne 0) { exit 1 }
} finally {
    Pop-Location
}
