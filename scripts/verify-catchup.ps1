[CmdletBinding()]
param(
    [switch]$ImportFunctions,
    [switch]$DryRun,
    [ValidateSet("Baseline", "Recording", "Full")]
    [string]$Phase = "Full",
    [string]$ApiBaseUrl = "http://127.0.0.1:8080",
    [string]$DeviceId,
    [string]$TerminalToken,
    [string]$ChannelId,
    [string]$RecordingPath,
    [ValidateRange(5, 120)]
    [int]$SegmentWaitSeconds = 120,
    [string]$DisableChannelScript,
    [string]$EnableChannelScript
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot

function Get-ObjectValue {
    param($Object, [string]$Name)
    if ($Object -is [hashtable]) { return $Object[$Name] }
    $property = $Object.PSObject.Properties[$Name]
    if ($null -eq $property) { return $null }
    return $property.Value
}

function Test-LocalApiBaseUri {
    param([Parameter(Mandatory)] [string]$ApiBaseUrl)
    try { $uri = [uri]$ApiBaseUrl } catch { return $false }
    if ($uri.Scheme -notin @("http", "https") -or [string]::IsNullOrWhiteSpace($uri.Host)) { return $false }
    if ($uri.Host -ieq "localhost") { return $true }
    $address = $null
    if (-not [System.Net.IPAddress]::TryParse($uri.Host, [ref]$address)) { return $false }
    if ([System.Net.IPAddress]::IsLoopback($address) -or $address.IsIPv6LinkLocal) { return $true }
    $bytes = $address.GetAddressBytes()
    return $bytes.Length -eq 4 -and (
        $bytes[0] -eq 10 -or
        ($bytes[0] -eq 172 -and $bytes[1] -ge 16 -and $bytes[1] -le 31) -or
        ($bytes[0] -eq 192 -and $bytes[1] -eq 168)
    )
}

function Get-RecorderPathIssues {
    param(
        [Parameter(Mandatory)] [string[]]$PublishedPaths,
        [Parameter(Mandatory)] $RecorderConfigs
    )
    $byName = @{}
    foreach ($config in @($RecorderConfigs)) {
        $name = Get-ObjectValue $config "name"
        if ($name -is [string] -and $name) { $byName[$name.TrimStart('/')] = $config }
    }
    $issues = [System.Collections.Generic.List[string]]::new()
    foreach ($publishedPath in $PublishedPaths) {
        $path = $publishedPath.Trim().TrimStart('/')
        $config = $byName[$path]
        if ($null -eq $config) {
            $issues.Add("Recorder is missing published path '$path'.")
            continue
        }
        $source = Get-ObjectValue $config "source"
        $transport = Get-ObjectValue $config "rtspTransport"
        $onDemand = Get-ObjectValue $config "sourceOnDemand"
        if ($source -ne "rtsp://mediamtx:8554/$path") { $issues.Add("Recorder path '$path' has a non-local RTSP source.") }
        if ($transport -ine "tcp") { $issues.Add("Recorder path '$path' is not configured for RTSP/TCP.") }
        if ($onDemand -ne $false) { $issues.Add("Recorder path '$path' must not be source-on-demand.") }
    }
    return $issues
}

function Invoke-LocalApiJson {
    param([string]$Url, [hashtable]$Headers)
    $response = Invoke-WebRequest -UseBasicParsing -Uri $Url -Headers $Headers -TimeoutSec 15
    return $response.Content | ConvertFrom-Json
}

function Get-ComposeRows {
    param([switch]$Recording)
    $arguments = @("compose")
    if ($Recording) { $arguments += @("-f", "compose.yaml", "-f", "compose.recording.yaml", "--profile", "recording") }
    $arguments += @("ps", "--format", "json")
    $lines = @(& docker @arguments)
    if ($LASTEXITCODE -ne 0) { throw "docker compose ps failed." }
    return @($lines | Where-Object { $_.Trim() } | ForEach-Object { $_ | ConvertFrom-Json })
}

function Assert-ServiceState {
    param($Rows, [string]$Service, [bool]$RequireHealth)
    $row = @($Rows | Where-Object { $_.Service -eq $Service }) | Select-Object -First 1
    if ($null -eq $row -or $row.State -ne "running") { throw "Service '$Service' is not running." }
    if ($RequireHealth -and $row.Health -ne "healthy") { throw "Service '$Service' is not healthy." }
}

function Get-RecorderConfigPaths {
    $code = "import urllib.request; print(urllib.request.urlopen('http://recorder-mediamtx:9997/v3/config/paths/list', timeout=10).read().decode())"
    $output = @(& docker compose exec -T api python -c $code)
    if ($LASTEXITCODE -ne 0) { throw "Unable to query recorder MediaMTX configuration through the API container." }
    $payload = ($output -join "`n") | ConvertFrom-Json
    $items = Get-ObjectValue $payload "items"
    if ($items -isnot [System.Collections.IEnumerable]) { throw "Recorder MediaMTX returned an invalid path configuration response." }
    return @($items)
}

function Get-PlaybackList {
    param([string]$ApiBaseUrl, [string]$Path)
    $encodedPath = [uri]::EscapeDataString($Path)
    $response = Invoke-WebRequest -UseBasicParsing -Uri "$($ApiBaseUrl.TrimEnd('/'))/playback/list?path=$encodedPath" -TimeoutSec 15
    $payload = $response.Content | ConvertFrom-Json
    if ($payload -isnot [System.Collections.IEnumerable]) { throw "Recorder playback list response is invalid." }
    return @($payload)
}

function Test-PlaybackMedia {
    param([string]$Url)
    $handler = [System.Net.Http.HttpClientHandler]::new()
    $client = [System.Net.Http.HttpClient]::new($handler)
    try {
        $response = $client.GetAsync($Url, [System.Net.Http.HttpCompletionOption]::ResponseHeadersRead).GetAwaiter().GetResult()
        if (-not $response.IsSuccessStatusCode) { throw "Playback request returned HTTP $([int]$response.StatusCode)." }
        $stream = $response.Content.ReadAsStreamAsync().GetAwaiter().GetResult()
        try {
            $buffer = [byte[]]::new(4096)
            $read = $stream.Read($buffer, 0, $buffer.Length)
            if ($read -le 0) { throw "Playback response contained no media bytes." }
        } finally { $stream.Dispose() }
    } finally { $client.Dispose(); $handler.Dispose() }
}

if ($ImportFunctions) { return }

if (-not (Test-LocalApiBaseUri -ApiBaseUrl $ApiBaseUrl)) {
    throw "ApiBaseUrl must be localhost, loopback, or a private LAN address."
}

. (Join-Path $PSScriptRoot "recording-watch.ps1")
$configuredPath = if ($RecordingPath) { $RecordingPath } else { Get-ConfiguredRecordingPath -WorkspaceRoot $root }
$runRecording = $Phase -in @("Recording", "Full")
$runBaseline = $Phase -in @("Baseline", "Full")

if ($DryRun) {
    $result = [ordered]@{
        mode = "dry-run"
        phase = $Phase
        api_base_url = $ApiBaseUrl
        recording_path_configured = -not [string]::IsNullOrWhiteSpace($configuredPath)
        recording_path_available = $false
        runtime_commands_started = $false
        prerequisites = @("Docker Desktop", "main services", "published recording channel", "terminal credentials", "additional NTFS recording disk")
    }
    if ($configuredPath) {
        try { $result.recording_path_available = (Resolve-RecordingDirectory -Path $configuredPath).Available } catch { $result.recording_path_error = $_.Exception.Message }
    }
    $result | ConvertTo-Json -Depth 4
    exit 0
}

if ([string]::IsNullOrWhiteSpace($DeviceId) -or [string]::IsNullOrWhiteSpace($TerminalToken) -or [string]::IsNullOrWhiteSpace($ChannelId)) {
    throw "DeviceId, TerminalToken, and ChannelId are required outside -DryRun."
}

Push-Location $root
try {
    docker info *> $null
    if ($LASTEXITCODE -ne 0) { throw "Docker Desktop is not available." }
    $headers = @{ Authorization = "Bearer $TerminalToken"; "X-Device-Id" = $DeviceId }
    $api = $ApiBaseUrl.TrimEnd('/')

    if ($runBaseline) {
        $liveRows = Get-ComposeRows
        foreach ($service in @("postgres", "mediamtx", "api", "nginx")) { Assert-ServiceState -Rows $liveRows -Service $service -RequireHealth $true }
        $recordingRows = @($liveRows | Where-Object { $_.Service -in @("recorder-mediamtx", "recording-manager") })
        if ($recordingRows.Count -ne 0) { throw "Baseline requires the recording profile to be stopped." }
        $ready = Invoke-WebRequest -UseBasicParsing -Uri "$api/health/ready" -TimeoutSec 10
        if ($ready.StatusCode -ne 200) { throw "Main readiness endpoint did not return HTTP 200." }
        Write-Host "baseline main services and readiness: passed"
    }

    if ($runRecording) {
        if ([string]::IsNullOrWhiteSpace($configuredPath)) { throw "IPTV_RECORDINGS_PATH is required for recording verification." }
        $disk = Resolve-RecordingDirectory -Path $configuredPath
        $env:IPTV_RECORDINGS_PATH = $disk.Path
        $recordingRows = Get-ComposeRows -Recording
        foreach ($service in @("recorder-mediamtx", "recording-manager")) { Assert-ServiceState -Rows $recordingRows -Service $service -RequireHealth $false }
        $storageCode = "import urllib.request; print(urllib.request.urlopen('http://recording-manager:8010/internal/v1/storage', timeout=10).read().decode())"
        $storageOutput = @(& docker compose exec -T api python -c $storageCode)
        if ($LASTEXITCODE -ne 0) { throw "Recording manager is not responsive." }
        $storage = ($storageOutput -join "`n") | ConvertFrom-Json
        if ((Get-ObjectValue $storage "state") -ne "ready") { throw "Recording manager storage state is not ready." }

        $configuration = Invoke-LocalApiJson -Url "$api/api/v1/terminal/config" -Headers $headers
        $publishedPaths = @($configuration.channels | Where-Object { $_.enabled -ne $false } | ForEach-Object { ([string]$_.media_path).TrimStart('/') } | Where-Object { $_ })
        if ($publishedPaths.Count -eq 0) { throw "Terminal configuration contains no enabled published channels." }
        $issues = @(Get-RecorderPathIssues -PublishedPaths $publishedPaths -RecorderConfigs (Get-RecorderConfigPaths))
        if ($issues.Count) { throw ($issues -join " ") }

        $rangeUrl = "$api/api/v1/terminal/channels/$ChannelId/catchup/ranges"
        $ranges = Invoke-LocalApiJson -Url $rangeUrl -Headers $headers
        if ($ranges.status -ne "available" -or @($ranges.ranges).Count -eq 0) {
            $deadline = [DateTimeOffset]::UtcNow.AddSeconds($SegmentWaitSeconds)
            do {
                Start-Sleep -Seconds 5
                $ranges = Invoke-LocalApiJson -Url $rangeUrl -Headers $headers
            } while (($ranges.status -ne "available" -or @($ranges.ranges).Count -eq 0) -and [DateTimeOffset]::UtcNow -lt $deadline)
        }
        if ($ranges.status -ne "available" -or @($ranges.ranges).Count -eq 0) { throw "No finalized recording became available within $SegmentWaitSeconds seconds." }
        $start = [uri]::EscapeDataString([string]$ranges.ranges[-1].start)
        $manifest = Invoke-LocalApiJson -Url "$api/api/v1/terminal/channels/$ChannelId/catchup/manifest?start=$start" -Headers $headers
        $firstBlock = @($manifest.blocks) | Select-Object -First 1
        if ($null -eq $firstBlock -or $firstBlock.url -notlike "/playback/get?*") { throw "Catch-up manifest did not contain a relative MP4 playback block." }
        Test-PlaybackMedia -Url "$api$($firstBlock.url)"
        Write-Host "recording path configuration, finalized segment, ranges, manifest, and playback: passed"

        if ($DisableChannelScript -or $EnableChannelScript) {
            if (-not (Test-Path -LiteralPath $DisableChannelScript -PathType Leaf) -or -not (Test-Path -LiteralPath $EnableChannelScript -PathType Leaf)) {
                throw "DisableChannelScript and EnableChannelScript must both name existing scripts."
            }
            $channelPath = ([string]($configuration.channels | Where-Object { $_.id -eq $ChannelId } | Select-Object -First 1).media_path).TrimStart('/')
            if (-not $channelPath) { throw "ChannelId is not in the current terminal configuration." }
            $before = @(Get-PlaybackList -ApiBaseUrl $api -Path $channelPath)
            & $DisableChannelScript $ChannelId
            if ($LASTEXITCODE -ne 0) { throw "DisableChannelScript failed." }
            try {
                Start-Sleep -Seconds $SegmentWaitSeconds
                $after = @(Get-PlaybackList -ApiBaseUrl $api -Path $channelPath)
                $beforeUrls = @($before | ForEach-Object { $_.url })
                if (@($after | Where-Object { $_.url -in $beforeUrls }).Count -ne $beforeUrls.Count) { throw "Disabling the test channel deleted retained media." }
                $newItems = @($after | Where-Object { $_.start -gt ([DateTimeOffset]::UtcNow.AddSeconds(-$SegmentWaitSeconds).ToString("o")) })
                if ($newItems.Count -gt 0) { throw "Disabling the test channel did not stop new recording." }
            } finally {
                & $EnableChannelScript $ChannelId
                if ($LASTEXITCODE -ne 0) { throw "EnableChannelScript failed; restore the test channel immediately." }
            }
            Write-Host "test-channel disable/retention check: passed"
        } else {
            throw "DisableChannelScript and EnableChannelScript are required to complete the channel disable/retention check."
        }
    }
} finally {
    Pop-Location
}
