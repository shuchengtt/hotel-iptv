$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$failed = $false
$previousComposeProject = $env:COMPOSE_PROJECT_NAME
$env:COMPOSE_PROJECT_NAME = "iptv"
Push-Location $root
try {
    $watcherScript = Join-Path $PSScriptRoot "recording-watch.ps1"
    $watcherMetadataPath = Join-Path $root ".runtime\\recording-watch.pid.json"
    . $watcherScript
    $watcherOk = $false
    if (Test-Path -LiteralPath $watcherMetadataPath -PathType Leaf) {
        try {
            $metadata = Get-Content -LiteralPath $watcherMetadataPath -Raw | ConvertFrom-Json
            $watcherOk = $null -ne $metadata.CreationTime -and (Test-RecordingWatchProcessOwnership -ProcessId ([int]$metadata.ProcessId) -WorkspaceRoot $root -ScriptPath $watcherScript -ExpectedCreationTime $metadata.CreationTime)
        } catch { $watcherOk = $false }
    }
    Write-Host ("watcher     {0}" -f $(if ($watcherOk) { "running" } else { "stopped" }))

    try {
        $configuredPath = Get-ConfiguredRecordingPath -WorkspaceRoot $root
        $disk = Resolve-RecordingDirectory -Path $configuredPath
        $diskOk = $disk.Available
        $diskState = "available"
    } catch {
        $diskOk = $false
        $diskState = if ([string]::IsNullOrWhiteSpace($configuredPath)) { "not configured" } else { "unavailable" }
    }
    Write-Host ("recording disk {0}" -f $diskState)

    docker info *> $null
    if ($LASTEXITCODE -ne 0) { throw "Docker Desktop 未启动或不可用。" }

    $liveServices = @("postgres", "mediamtx", "api", "nginx")
    $recordingServices = @("recorder-mediamtx", "recording-manager")
    $rows = @(docker compose ps --format json | ForEach-Object { $_ | ConvertFrom-Json })
    if (-not [string]::IsNullOrWhiteSpace($configuredPath)) {
        $env:IPTV_RECORDINGS_PATH = $configuredPath
        $recordingRows = @(docker compose -f compose.yaml -f compose.recording.yaml --profile recording ps --format json | ForEach-Object { $_ | ConvertFrom-Json })
        $rows += $recordingRows
    }
    $expected = $liveServices + $recordingServices
    foreach ($service in $expected) {
        $row = $rows | Where-Object { $_.Service -eq $service } | Select-Object -First 1
        $isRecorder = $service -in $recordingServices
        $ok = $null -ne $row -and $row.State -eq "running" -and ($isRecorder -or $row.Health -eq "healthy")
        $state = if ($ok) { if ($isRecorder) { "running" } else { "healthy" } } elseif ($isRecorder -and -not $diskOk) { "profile disabled" } else { "unavailable" }
        Write-Host ("{0,-16} {1}" -f $service, $state)
        if (-not $isRecorder -and -not $ok) { $failed = $true }
    }

    try {
        $http = Invoke-WebRequest -UseBasicParsing -Uri "http://localhost:8080/health/ready" -TimeoutSec 5
        $httpOk = $http.StatusCode -eq 200
    } catch { $httpOk = $false }
    Write-Host ("HTTP 8080  {0}" -f $(if ($httpOk) { "reachable" } else { "unreachable" }))
    if (-not $httpOk) { $failed = $true }

    $warmHls = 0
    foreach ($number in 1..10) {
        try {
            $playlist = Invoke-WebRequest -UseBasicParsing -Uri "http://localhost:8080/live-hls/live/cctv$number/index.m3u8" -TimeoutSec 5
            $content = if ($playlist.Content -is [byte[]]) {
                [System.Text.Encoding]::UTF8.GetString($playlist.Content)
            } else {
                [string]$playlist.Content
            }
            if ($playlist.StatusCode -eq 200 -and $content -match "(?m)^#EXTM3U\s*$") { $warmHls++ }
        } catch { }
    }
    Write-Host ("HLS warm   {0}/10 readable" -f $warmHls)
    if ($warmHls -ne 10) { $failed = $true }

    $client = [System.Net.Sockets.TcpClient]::new()
    try {
        $task = $client.ConnectAsync("127.0.0.1", 8554)
        $tcpOk = $task.Wait(3000) -and $client.Connected
    } catch { $tcpOk = $false } finally { $client.Dispose() }
    Write-Host ("RTSP 8554  {0}" -f $(if ($tcpOk) { "reachable" } else { "unreachable" }))
    if (-not $tcpOk) { $failed = $true }
} finally {
    $env:COMPOSE_PROJECT_NAME = $previousComposeProject
    Pop-Location
}
if ($failed) { exit 1 }
