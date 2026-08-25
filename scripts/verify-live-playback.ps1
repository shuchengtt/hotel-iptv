param(
    [string]$BaseUrl = "http://127.0.0.1:8080",
    [string]$AdminUsername = "admin",
    [string]$AdminPassword = $env:IPTV_ADMIN_PASSWORD,
    [string]$ComposeProject = "iptv",
    [string]$OutputPath = "",
    [switch]$DryRun,
    [switch]$NoRun
)

$ErrorActionPreference = "Stop"

function ConvertTo-FlatObjectArray {
    param($Items)
    $result = [System.Collections.Generic.List[object]]::new()
    foreach ($item in @($Items)) {
        if ($item -is [System.Array]) {
            foreach ($nested in $item) { $result.Add($nested) }
        } else {
            $result.Add($item)
        }
    }
    return $result.ToArray()
}

function Test-HlsPlaylistContent {
    param($Content)
    if ($Content -is [byte[]]) {
        $text = [System.Text.Encoding]::UTF8.GetString($Content)
    } else {
        $text = [string]$Content
    }
    return $text -match "(?m)^#EXTM3U\s*$"
}

function Invoke-NativeCapture {
    param([string]$FilePath, [string]$Arguments)
    $startInfo = New-Object System.Diagnostics.ProcessStartInfo
    $startInfo.FileName = $FilePath
    $startInfo.Arguments = $Arguments
    $startInfo.UseShellExecute = $false
    $startInfo.CreateNoWindow = $true
    $startInfo.RedirectStandardOutput = $true
    $startInfo.RedirectStandardError = $true
    $process = New-Object System.Diagnostics.Process
    $process.StartInfo = $startInfo
    if (-not $process.Start()) { throw "Failed to start $FilePath." }
    $stdoutTask = $process.StandardOutput.ReadToEndAsync()
    $stderrTask = $process.StandardError.ReadToEndAsync()
    $process.WaitForExit()
    $result = [pscustomobject]@{
        ExitCode = $process.ExitCode
        Stdout = $stdoutTask.Result
        Stderr = $stderrTask.Result
    }
    $process.Dispose()
    return $result
}

function Get-LiveConfigIssues {
    param([object[]]$Channels)
    $Channels = @(ConvertTo-FlatObjectArray -Items $Channels)
    $issues = [System.Collections.Generic.List[string]]::new()
    if ($Channels.Count -ne 10) { $issues.Add("Published config must contain exactly 10 channels.") }
    $numbers = @($Channels | ForEach-Object { [int]$_.number })
    if (@($numbers | Sort-Object -Unique).Count -ne $numbers.Count) {
        $issues.Add("Published channel numbers must be unique.")
    }
    foreach ($channel in $Channels) {
        $number = [int]$channel.number
        if ([string]$channel.slug -ne "cctv$number") { $issues.Add("Channel $number has an unexpected slug.") }
        if ([string]$channel.preferred_protocol -ne "hls") { $issues.Add("Channel $number does not prefer HLS.") }
        $expectedPath = "/live-hls/live/cctv$number/index.m3u8"
        try { $path = ([uri][string]$channel.hls_url).AbsolutePath } catch { $path = "" }
        if ($path -ne $expectedPath) { $issues.Add("Channel $number has an unexpected local HLS URL.") }
    }
    foreach ($number in 1..10) {
        if ($number -notin $numbers) { $issues.Add("CCTV$number is missing from the published config.") }
    }
    return $issues
}

function Get-LiveRuntimeIssues {
    param([object[]]$Streams)
    $Streams = @(ConvertTo-FlatObjectArray -Items $Streams)
    $issues = [System.Collections.Generic.List[string]]::new()
    if ($Streams.Count -ne 10) { $issues.Add("Runtime must expose exactly 10 published streams.") }
    foreach ($number in 1..10) {
        $stream = $Streams | Where-Object { [int]$_.number -eq $number } | Select-Object -First 1
        if ($null -eq $stream) {
            $issues.Add("CCTV$number has no runtime row.")
            continue
        }
        if ([string]$stream.state -ne "running") { $issues.Add("CCTV$number is not running.") }
        if ($stream.path_ready -ne $true) { $issues.Add("CCTV$number MediaMTX path is not ready.") }
        if ($stream.hls_ready -ne $true) { $issues.Add("CCTV$number HLS output is not ready.") }
        if ([string]$stream.processing_profile -notin @("copy", "audio_transcode", "audio_resync")) {
            $issues.Add("CCTV$number uses a video-transcoding or unknown profile.")
        }
        if ([string]$stream.output_video_codec -ne "h264") { $issues.Add("CCTV$number output video is not H.264.") }
        if ([string]$stream.output_audio_codec -ne "aac") { $issues.Add("CCTV$number output audio is not AAC.") }
    }
    return $issues
}

function Invoke-JsonRequest {
    param(
        [string]$Method,
        [string]$Uri,
        [object]$Body = $null,
        [hashtable]$Headers = @{},
        $WebSession = $null
    )
    $parameters = @{
        Method = $Method
        Uri = $Uri
        Headers = $Headers
        TimeoutSec = 20
    }
    if ($null -ne $Body) {
        $parameters.Body = ($Body | ConvertTo-Json -Depth 8)
        $parameters.ContentType = "application/json"
    }
    if ($null -ne $WebSession) { $parameters.WebSession = $WebSession }
    return Invoke-RestMethod @parameters
}

if ($NoRun) { return }

$root = Split-Path -Parent $PSScriptRoot
if ($DryRun) {
    [ordered]@{
        mode = "dry-run"
        runtime_commands_started = $false
        base_url = $BaseUrl.TrimEnd("/")
        required_channels = @(1..10 | ForEach-Object { "cctv$_" })
    } | ConvertTo-Json -Depth 4
    return
}
if ([string]::IsNullOrWhiteSpace($AdminPassword)) {
    throw "Set IPTV_ADMIN_PASSWORD or pass -AdminPassword."
}
if ([string]::IsNullOrWhiteSpace($OutputPath)) {
    $OutputPath = Join-Path $root "artifacts\live-playback-runtime.json"
}
$OutputPath = [System.IO.Path]::GetFullPath($OutputPath)
$base = $BaseUrl.TrimEnd("/")
$issues = [System.Collections.Generic.List[string]]::new()
$checks = [System.Collections.Generic.List[object]]::new()
$previousComposeProject = $env:COMPOSE_PROJECT_NAME
$env:COMPOSE_PROJECT_NAME = $ComposeProject

Push-Location $root
try {
    docker info *> $null
    if ($LASTEXITCODE -ne 0) { throw "Docker Desktop is unavailable." }

    $installationId = "acceptance-$([guid]::NewGuid().ToString('N'))"
    $registration = Invoke-JsonRequest -Method Post -Uri "$base/api/v1/terminal/register" -Body @{
        installation_id = $installationId
        app_version = "acceptance-check"
    }
    if (-not $registration.token) { throw "Fresh acceptance terminal registration did not return a token." }
    $terminalHeaders = @{
        Authorization = "Bearer $($registration.token)"
        "X-Device-Id" = [string]$registration.device_id
    }
    $config = Invoke-JsonRequest -Method Get -Uri "$base/api/v1/terminal/config" -Headers $terminalHeaders
    foreach ($item in @(Get-LiveConfigIssues -Channels @($config.channels))) { $issues.Add($item) }

    $null = Get-Command Invoke-WebRequest
    $adminSession = New-Object Microsoft.PowerShell.Commands.WebRequestSession
    $null = Invoke-JsonRequest -Method Post -Uri "$base/api/v1/admin/auth/login" -Body @{
        username = $AdminUsername
        password = $AdminPassword
    } -WebSession $adminSession
    $streamResponse = Invoke-JsonRequest -Method Get -Uri "$base/api/v1/admin/runtime/streams" -WebSession $adminSession
    $streams = @(ConvertTo-FlatObjectArray -Items $streamResponse)
    foreach ($item in @(Get-LiveRuntimeIssues -Streams $streams)) { $issues.Add($item) }

    foreach ($channel in @($config.channels | Sort-Object number)) {
        $number = [int]$channel.number
        $hlsReachable = $false
        try {
            $playlist = Invoke-WebRequest -UseBasicParsing -Uri ([string]$channel.hls_url) -TimeoutSec 15
            $hlsReachable = $playlist.StatusCode -eq 200 -and (Test-HlsPlaylistContent -Content $playlist.Content)
        } catch { }
        if (-not $hlsReachable) { $issues.Add("CCTV$number HLS playlist is not readable through Nginx.") }

        $probeUrl = "http://mediamtx:8888/live/cctv$number/index.m3u8"
        $probeArguments = "compose exec -T api ffprobe -v error -rw_timeout 10000000 " +
            "-show_streams -show_format -of json $probeUrl"
        $probeCapture = Invoke-NativeCapture -FilePath (Get-Command docker).Source -Arguments $probeArguments
        $probeOutput = $probeCapture.Stdout
        $probeOk = $probeCapture.ExitCode -eq 0
        $videoCodec = $null
        $audioCodec = $null
        if ($probeOk) {
            try {
                $probe = $probeOutput | ConvertFrom-Json
                $videoCodec = [string](($probe.streams | Where-Object codec_type -eq "video" | Select-Object -First 1).codec_name)
                $audioCodec = [string](($probe.streams | Where-Object codec_type -eq "audio" | Select-Object -First 1).codec_name)
            } catch { $probeOk = $false }
        }
        if (-not $probeOk) { $issues.Add("CCTV$number ffprobe failed.") }
        elseif ($videoCodec -ne "h264" -or $audioCodec -ne "aac") {
            $issues.Add("CCTV$number ffprobe did not report H.264/AAC.")
        }
        $checks.Add([ordered]@{
            number = $number
            slug = [string]$channel.slug
            hls_url = [string]$channel.hls_url
            hls_reachable = $hlsReachable
            video_codec = $videoCodec
            audio_codec = $audioCodec
        })
    }

    $restartCounts = [ordered]@{}
    foreach ($service in @("postgres", "mediamtx", "api", "nginx")) {
        $containerId = (docker compose ps -q $service).Trim()
        $count = if ($containerId) { [int](docker inspect --format "{{.RestartCount}}" $containerId) } else { -1 }
        $restartCounts[$service] = $count
        if ($count -ne 0) { $issues.Add("Service $service has restart count $count.") }
    }
    $resourceLogs = (& docker compose logs --since 10m api mediamtx 2>&1 | Out-String)
    $resourceFailure = $resourceLogs -match "(?i)(out of memory|resource temporarily unavailable|too many open files|fatal error)"
    if ($resourceFailure) { $issues.Add("Recent API or MediaMTX logs contain a resource exhaustion error.") }

    $report = [ordered]@{
        mode = "runtime"
        generated_at = (Get-Date).ToString("o")
        base_url = $base
        published_version = $config.version
        passed = $issues.Count -eq 0
        issues = $issues
        channels = $checks
        runtime_streams = $streams
        restart_counts = $restartCounts
        resource_exhaustion_detected = $resourceFailure
    }
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $OutputPath) | Out-Null
    $report | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath $OutputPath -Encoding UTF8
    $report | ConvertTo-Json -Depth 6
    if ($issues.Count -gt 0) { throw "Live playback verification failed with $($issues.Count) issue(s). See $OutputPath" }
} finally {
    $env:COMPOSE_PROJECT_NAME = $previousComposeProject
    Pop-Location
}
