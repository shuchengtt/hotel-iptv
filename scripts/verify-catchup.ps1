[CmdletBinding()]
param(
    [switch]$ImportFunctions,
    [switch]$DryRun,
    [ValidateSet("Baseline", "Recording", "Full")]
    [string]$Phase = "Full",
    [string]$ApiBaseUrl = "http://127.0.0.1:8080",
    [string]$DeviceId = $env:IPTV_VERIFY_DEVICE_ID,
    [string]$TerminalToken = $env:IPTV_VERIFY_TERMINAL_TOKEN,
    [string]$ChannelId,
    [string]$RecordingPath,
    [ValidateRange(5, 120)]
    [int]$SegmentWaitSeconds = 120,
    [string]$DisableChannelScript,
    [string]$EnableChannelScript
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot "recording-watch.ps1")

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
    if ($ApiBaseUrl -match '[\x00-\x1F]' -or $ApiBaseUrl.Contains('"') -or $ApiBaseUrl.Contains("'") -or $uri.Scheme -notin @("http", "https") -or [string]::IsNullOrWhiteSpace($uri.Host) -or $uri.UserInfo -or $uri.Query -or $uri.Fragment -or $uri.AbsolutePath -notin @("", "/")) { return $false }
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

function Test-OwnedRecordingWatcherRunning {
    param(
        [Parameter(Mandatory)] [string]$WorkspaceRoot,
        [string]$MetadataPath,
        [scriptblock]$ProcessLookupAction,
        [scriptblock]$ProcessListAction
    )
    $workspace = Get-CanonicalLiteralPath -Path $WorkspaceRoot
    if ($null -eq $workspace) { throw "Recording watcher workspace could not be resolved." }
    $watcherScript = Get-CanonicalLiteralPath -Path (Join-Path $workspace "scripts\recording-watch.ps1")
    if ($null -eq $watcherScript) { throw "Recording watcher script could not be resolved." }
    if ([string]::IsNullOrWhiteSpace($MetadataPath)) { $MetadataPath = Join-Path $workspace ".runtime\recording-watch.pid.json" }
    if ($null -eq $ProcessLookupAction) { $ProcessLookupAction = { param($id) Get-CimInstance Win32_Process -Filter "ProcessId = $id" -ErrorAction SilentlyContinue } }
    if ($null -eq $ProcessListAction) { $ProcessListAction = { Get-CimInstance Win32_Process } }
    if (Test-Path -LiteralPath $MetadataPath -PathType Leaf) {
        try { $metadata = Get-Content -LiteralPath $MetadataPath -Raw | ConvertFrom-Json } catch { $metadata = $null }
        if ($null -ne $metadata -and $null -ne $metadata.CreationTime -and (Test-RecordingWatchProcessOwnership -ProcessId ([int]$metadata.ProcessId) -WorkspaceRoot $workspace -ScriptPath $watcherScript -ExpectedCreationTime $metadata.CreationTime -ProcessLookupAction $ProcessLookupAction)) { return $true }
    }
    return $null -ne (@(& $ProcessListAction) | Where-Object { Test-RecordingWatchProcessDetails -Process $_ -WorkspaceRoot $workspace -ScriptPath $watcherScript } | Select-Object -First 1)
}

function Invoke-FullRecordingLifecycle {
    param(
        [Parameter(Mandatory)] [string]$WorkspaceRoot,
        [Parameter(Mandatory)] [scriptblock]$WatcherRunningAction,
        [Parameter(Mandatory)] [scriptblock]$AssertBaselineAction,
        [Parameter(Mandatory)] [scriptblock]$StartProfileAction,
        [Parameter(Mandatory)] [scriptblock]$WaitProfileAction,
        [Parameter(Mandatory)] [scriptblock]$RecordingChecksAction,
        [Parameter(Mandatory)] [scriptblock]$StopProfileAction,
        [scriptblock]$MutexFactoryAction
    )
    return Invoke-WithRecordingWatchStartupMutex -WorkspaceRoot $WorkspaceRoot -MutexFactoryAction $MutexFactoryAction -Action {
        if (& $WatcherRunningAction) { throw "Recording watcher is running; Full verification will not race it." }
        & $AssertBaselineAction
        if (& $WatcherRunningAction) { throw "Recording watcher started during baseline; Full verification will not start the profile." }
        $profileCleanupOwned = $false
        try {
            $profileCleanupOwned = $true
            & $StartProfileAction
            & $WaitProfileAction
            & $RecordingChecksAction
        } finally {
            if ($profileCleanupOwned) {
                try { & $StopProfileAction } catch { throw "Full verification cleanup failed for verifier-owned recording services: $($_.Exception.Message)" }
            }
        }
    }
}

function Test-StrictUuid {
    param([string]$Value)
    $parsed = [guid]::Empty
    return -not [string]::IsNullOrWhiteSpace($Value) -and [guid]::TryParseExact($Value, "D", [ref]$parsed)
}

function Get-RecorderPathIssues {
    param(
        [Parameter(Mandatory)] [string[]]$PublishedPaths,
        [Parameter(Mandatory)] $RecorderConfigs,
        [Parameter(Mandatory)] $RuntimePaths
    )
    $byName = @{}
    $runtimeByName = @{}
    foreach ($config in @($RecorderConfigs)) {
        $name = Get-ObjectValue $config "name"
        if ($name -is [string] -and $name) { $byName[$name.TrimStart('/')] = $config }
    }
    foreach ($runtimePath in @($RuntimePaths)) {
        $name = Get-ObjectValue $runtimePath "name"
        if ($name -is [string] -and $name) { $runtimeByName[$name.TrimStart('/')] = $runtimePath }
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
        $record = Get-ObjectValue $config "record"
        $runtime = $runtimeByName[$path]
        if ($source -ne "rtsp://mediamtx:8554/$path") { $issues.Add("Recorder path '$path' has a non-local RTSP source.") }
        if ($transport -ine "tcp") { $issues.Add("Recorder path '$path' is not configured for RTSP/TCP.") }
        if ($onDemand -ne $false) { $issues.Add("Recorder path '$path' must not be source-on-demand.") }
        if ($record -ne $true) { $issues.Add("Recorder path '$path' is not record-enabled.") }
        if ($null -eq $runtime -or (Get-ObjectValue $runtime "sourceReady") -ne $true) { $issues.Add("Recorder path '$path' source is not ready.") }
    }
    return $issues
}

function Get-StrictlyNewerFinalizedPaths {
    param([hashtable]$Before, [hashtable]$After)
    $newer = [System.Collections.Generic.List[string]]::new()
    foreach ($path in $Before.Keys) {
        $beforeValue = [DateTimeOffset]::MinValue
        $afterValue = [DateTimeOffset]::MinValue
        if (-not [DateTimeOffset]::TryParse([string]$After[$path], [ref]$afterValue)) { continue }
        if (-not [DateTimeOffset]::TryParse([string]$Before[$path], [ref]$beforeValue) -or $afterValue -gt $beforeValue) { $newer.Add($path) }
    }
    return $newer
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

function Invoke-RecordingProfilePython {
    param([Parameter(Mandatory)] [string]$Code)
    $arguments = @("compose", "-f", "compose.yaml", "-f", "compose.recording.yaml", "--profile", "recording", "exec", "-T", "recording-manager", "python", "-c", $Code)
    $output = @(& docker @arguments)
    if ($LASTEXITCODE -ne 0) { throw "Unable to query the recorder through the recording profile network." }
    return $output -join "`n"
}

function Get-RecorderPathState {
    $code = "import json,urllib.request; base='http://recorder-mediamtx:9997/v3'; result={}; [result.update({name:json.load(urllib.request.urlopen(base+path,timeout=10)).get('items',[])}) for name,path in [('configs','/config/paths/list'),('runtime','/paths/list')]]; print(json.dumps(result))"
    $payload = Invoke-RecordingProfilePython -Code $code | ConvertFrom-Json
    $configs = Get-ObjectValue $payload "configs"
    $runtime = Get-ObjectValue $payload "runtime"
    if ($configs -isnot [System.Collections.IEnumerable] -or $runtime -isnot [System.Collections.IEnumerable]) { throw "Recorder MediaMTX returned an invalid path response." }
    return [pscustomobject]@{ Configs = @($configs); Runtime = @($runtime) }
}

function Get-RecordingManagerStorage {
    $code = "import urllib.request; print(urllib.request.urlopen('http://127.0.0.1:8010/internal/v1/storage',timeout=10).read().decode())"
    return Invoke-RecordingProfilePython -Code $code | ConvertFrom-Json
}

function Get-RecordingSnapshot {
    param([string]$ApiBaseUrl, [string[]]$Paths)
    $snapshot = @{}
    foreach ($path in $Paths) {
        $items = @(Get-PlaybackList -ApiBaseUrl $ApiBaseUrl -Path $path)
        $latest = $items | ForEach-Object { Get-ObjectValue $_ "start" } | Where-Object { $_ } | Sort-Object | Select-Object -Last 1
        $snapshot[$path] = [string]$latest
    }
    return $snapshot
}

function Wait-ForNewFinalizedRecording {
    param([string]$ApiBaseUrl, [string[]]$Paths, [hashtable]$Before, [string]$RequiredPath, [int]$TimeoutSeconds)
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds($TimeoutSeconds)
    do {
        $after = Get-RecordingSnapshot -ApiBaseUrl $ApiBaseUrl -Paths $Paths
        $newer = @(Get-StrictlyNewerFinalizedPaths -Before $Before -After $after)
        if ($newer -contains $RequiredPath) { return $after }
        Start-Sleep -Seconds 5
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    throw "No strictly newer finalized recording for '$RequiredPath' appeared within $TimeoutSeconds seconds."
}

function Start-OwnedRecordingProfile {
    param([Parameter(Mandatory)] [string]$RecordingPath)
    $env:IPTV_RECORDINGS_PATH = $RecordingPath
    $arguments = @("compose", "-f", "compose.yaml", "-f", "compose.recording.yaml", "--profile", "recording", "up", "-d", "recorder-mediamtx", "recording-manager")
    & docker @arguments
    if ($LASTEXITCODE -ne 0) { throw "Failed to start the recording profile." }
}

function Stop-OwnedRecordingProfile {
    $arguments = @("compose", "-f", "compose.yaml", "-f", "compose.recording.yaml", "--profile", "recording", "stop", "recorder-mediamtx", "recording-manager")
    & docker @arguments
    if ($LASTEXITCODE -ne 0) { throw "Failed to stop verifier-owned recording services." }
}

function Wait-ForRecordingProfileReady {
    param([int]$TimeoutSeconds)
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds($TimeoutSeconds)
    do {
        try {
            $rows = Get-ComposeRows -Recording
            foreach ($service in @("recorder-mediamtx", "recording-manager")) { Assert-ServiceState -Rows $rows -Service $service -RequireHealth $false }
            $storage = Get-RecordingManagerStorage
            if ((Get-ObjectValue $storage "state") -eq "ready") { return }
        } catch { }
        Start-Sleep -Seconds 2
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    throw "Recording profile did not become ready within $TimeoutSeconds seconds."
}

function Invoke-DisableWithRestoration {
    param(
        [Parameter(Mandatory)] [scriptblock]$DisableAction,
        [Parameter(Mandatory)] [scriptblock]$EnableAction,
        [Parameter(Mandatory)] [scriptblock]$VerifyRestorationAction,
        [scriptblock]$VerifyDisabledAction
    )
    $disableAttempted = $false
    try {
        $disableAttempted = $true
        & $DisableAction
        if ($VerifyDisabledAction) { & $VerifyDisabledAction }
    } finally {
        if ($disableAttempted) {
            & $EnableAction
            & $VerifyRestorationAction
        }
    }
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

$configuredPath = if ($RecordingPath) { $RecordingPath } else { Get-ConfiguredRecordingPath -WorkspaceRoot $root }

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

if (-not (Test-StrictUuid -Value $DeviceId) -or -not (Test-StrictUuid -Value $ChannelId) -or [string]::IsNullOrWhiteSpace($TerminalToken)) {
    throw "DeviceId and ChannelId must be UUIDs and TerminalToken is required outside -DryRun."
}

$validatedDisk = $null
if ($Phase -eq "Full") {
    if ([string]::IsNullOrWhiteSpace($configuredPath)) { throw "IPTV_RECORDINGS_PATH is required for Full verification." }
    $validatedDisk = Resolve-RecordingDirectory -Path $configuredPath
    $env:IPTV_RECORDINGS_PATH = $validatedDisk.Path
}

Push-Location $root
try {
    docker info *> $null
    if ($LASTEXITCODE -ne 0) { throw "Docker Desktop is not available." }
    $headers = @{ Authorization = "Bearer $TerminalToken"; "X-Device-Id" = $DeviceId }
    $api = $ApiBaseUrl.TrimEnd('/')

    $assertBaseline = {
        $liveRows = Get-ComposeRows
        foreach ($service in @("postgres", "mediamtx", "api", "nginx")) { Assert-ServiceState -Rows $liveRows -Service $service -RequireHealth $true }
        $recordingRows = @(Get-ComposeRows -Recording | Where-Object { $_.Service -in @("recorder-mediamtx", "recording-manager") })
        if ($recordingRows.Count -ne 0) { throw "Baseline requires the recording profile to be stopped." }
        $ready = Invoke-WebRequest -UseBasicParsing -Uri "$api/health/ready" -TimeoutSec 10
        if ($ready.StatusCode -ne 200) { throw "Main readiness endpoint did not return HTTP 200." }
        Write-Host "baseline main services and readiness: passed"
    }

    $runRecordingChecks = {
        $configuration = Invoke-LocalApiJson -Url "$api/api/v1/terminal/config" -Headers $headers
        $publishedPaths = @($configuration.channels | Where-Object { $_.enabled -ne $false } | ForEach-Object { ([string]$_.media_path).TrimStart('/') } | Where-Object { $_ })
        if ($publishedPaths.Count -eq 0) { throw "Terminal configuration contains no enabled published channels." }
        $selectedChannel = $configuration.channels | Where-Object { $_.id -eq $ChannelId } | Select-Object -First 1
        $channelPath = ([string](Get-ObjectValue $selectedChannel "media_path")).TrimStart('/')
        if (-not $channelPath -or $channelPath -notin $publishedPaths) { throw "ChannelId is not an enabled current published channel." }
        $recorderState = Get-RecorderPathState
        $issues = @(Get-RecorderPathIssues -PublishedPaths $publishedPaths -RecorderConfigs $recorderState.Configs -RuntimePaths $recorderState.Runtime)
        if ($issues.Count) { throw ($issues -join " ") }

        $beforeSnapshot = Get-RecordingSnapshot -ApiBaseUrl $api -Paths $publishedPaths
        $afterSnapshot = Wait-ForNewFinalizedRecording -ApiBaseUrl $api -Paths $publishedPaths -Before $beforeSnapshot -RequiredPath $channelPath -TimeoutSeconds $SegmentWaitSeconds

        $rangeUrl = "$api/api/v1/terminal/channels/$ChannelId/catchup/ranges"
        $ranges = Invoke-LocalApiJson -Url $rangeUrl -Headers $headers
        if ($ranges.status -ne "available" -or @($ranges.ranges).Count -eq 0) { throw "The strictly newer finalized recording is not available through catch-up ranges." }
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
            $before = @(Get-PlaybackList -ApiBaseUrl $api -Path $channelPath)
            Invoke-DisableWithRestoration `
                -DisableAction {
                    & $DisableChannelScript $ChannelId
                    if ($LASTEXITCODE -ne 0) { throw "DisableChannelScript failed." }
                } `
                -VerifyDisabledAction {
                    Start-Sleep -Seconds $SegmentWaitSeconds
                    $after = @(Get-PlaybackList -ApiBaseUrl $api -Path $channelPath)
                    $beforeUrls = @($before | ForEach-Object { $_.url })
                    if (@($after | Where-Object { $_.url -in $beforeUrls }).Count -ne $beforeUrls.Count) { throw "Disabling the test channel deleted retained media." }
                    $newItems = @($after | Where-Object { $_.start -gt ([DateTimeOffset]::UtcNow.AddSeconds(-$SegmentWaitSeconds).ToString("o")) })
                    if ($newItems.Count -gt 0) { throw "Disabling the test channel did not stop new recording." }
                } `
                -EnableAction {
                    & $EnableChannelScript $ChannelId
                    if ($LASTEXITCODE -ne 0) { throw "EnableChannelScript failed; restore the test channel immediately." }
                } `
                -VerifyRestorationAction {
                    $restoredState = Get-RecorderPathState
                    $restoredIssues = @(Get-RecorderPathIssues -PublishedPaths @($channelPath) -RecorderConfigs $restoredState.Configs -RuntimePaths $restoredState.Runtime)
                    if ($restoredIssues.Count) { throw "Test channel restoration could not be verified: $($restoredIssues -join ' ')" }
                }
            Write-Host "test-channel disable/retention check: passed"
        } else {
            throw "DisableChannelScript and EnableChannelScript are required to complete the channel disable/retention check."
        }
    }

    if ($Phase -eq "Full") {
        Invoke-FullRecordingLifecycle `
            -WorkspaceRoot $root `
            -WatcherRunningAction { Test-OwnedRecordingWatcherRunning -WorkspaceRoot $root } `
            -AssertBaselineAction $assertBaseline `
            -StartProfileAction { Start-OwnedRecordingProfile -RecordingPath $validatedDisk.Path } `
            -WaitProfileAction { Wait-ForRecordingProfileReady -TimeoutSeconds 60 } `
            -RecordingChecksAction $runRecordingChecks `
            -StopProfileAction { Stop-OwnedRecordingProfile }
    } elseif ($Phase -eq "Baseline") {
        & $assertBaseline
    } else {
        if ([string]::IsNullOrWhiteSpace($configuredPath)) { throw "IPTV_RECORDINGS_PATH is required for recording verification." }
        $disk = Resolve-RecordingDirectory -Path $configuredPath
        $env:IPTV_RECORDINGS_PATH = $disk.Path
        Wait-ForRecordingProfileReady -TimeoutSeconds 60
        & $runRecordingChecks
    }
} finally {
    Pop-Location
}
