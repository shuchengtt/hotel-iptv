[CmdletBinding()]
param(
    [switch]$DryRun,
    [string]$ApiBaseUrl = "http://127.0.0.1:8080",
    [string]$DeviceId,
    [string]$TerminalToken,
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

function Get-JsonLines {
    param([string[]]$Lines)
    return @($Lines | Where-Object { $_.Trim() } | ForEach-Object { try { $_ | ConvertFrom-Json } catch { [pscustomobject]@{ raw = $_; parse_error = $_.Exception.Message } } })
}

function Get-MediaMtxCounts {
    $code = "import json,urllib.request; urls={'main_paths':'http://mediamtx:9997/v3/paths/list','main_sessions':'http://mediamtx:9997/v3/rtspsessions/list','recorder_paths':'http://recorder-mediamtx:9997/v3/config/paths/list'}; result={}; [result.update({name:len(json.load(urllib.request.urlopen(url,timeout=5)).get('items',[]))}) if True else None for name,url in urls.items()]; print(json.dumps(result))"
    $output = @(& docker compose exec -T api python -c $code)
    if ($LASTEXITCODE -ne 0) { return [pscustomobject]@{ error = "MediaMTX query failed" } }
    return ($output -join "`n") | ConvertFrom-Json
}

function Get-DiskCounters {
    try {
        $counters = Get-Counter -Counter "\PhysicalDisk(*)\Disk Read Bytes/sec", "\PhysicalDisk(*)\Disk Write Bytes/sec" -ErrorAction Stop
        return @($counters.CounterSamples | ForEach-Object { [pscustomobject]@{ path = $_.Path; value = $_.CookedValue } })
    } catch { return [pscustomobject]@{ unavailable = $_.Exception.Message } }
}

function Get-TelemetrySnapshot {
    $stats = Get-JsonLines -Lines @(& docker stats --no-stream --format '{{json .}}')
    return [ordered]@{
        captured_at = [DateTimeOffset]::UtcNow.ToString("o")
        mediamtx = Get-MediaMtxCounts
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
    if ([string]::IsNullOrWhiteSpace($DeviceId) -or [string]::IsNullOrWhiteSpace($TerminalToken) -or [string]::IsNullOrWhiteSpace($ChannelId)) { throw "DeviceId, TerminalToken, and ChannelId are required outside -DryRun." }
    docker info *> $null
    if ($LASTEXITCODE -ne 0) { throw "Docker Desktop is not available." }
    $initialCounts = Get-MediaMtxCounts
    if ($initialCounts.recorder_paths -lt $MinimumRecorderPaths) { throw "Recorder has fewer than $MinimumRecorderPaths configured paths." }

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
        $catchupArguments = "`"$pythonScript`" --api-base-url `"$ApiBaseUrl`" --device-id `"$DeviceId`" --terminal-token `"$TerminalToken`" --channel-id `"$ChannelId`" --sessions $CatchupSessions --duration-seconds $durationSeconds --output `"$clientReport`""
        $catchupProcess = Start-Process -FilePath python.exe -ArgumentList $catchupArguments -WorkingDirectory $root -PassThru
        do {
            $metrics.Add([pscustomobject](Get-TelemetrySnapshot))
            Start-Sleep -Seconds $MetricsIntervalSeconds
        } while (-not $rtspProcess.HasExited -or -not $catchupProcess.HasExited)
        $rtspProcess.WaitForExit()
        $catchupProcess.WaitForExit()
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
