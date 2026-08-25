$ErrorActionPreference = "Stop"
$verifyScript = Join-Path $PSScriptRoot "verify-live-playback.ps1"

function Assert-True([bool]$Condition, [string]$Message) {
    if (-not $Condition) { throw $Message }
}

. $verifyScript -NoRun

$playlistBytes = [System.Text.Encoding]::UTF8.GetBytes("#EXTM3U`n#EXT-X-VERSION:9")
Assert-True (Test-HlsPlaylistContent -Content $playlistBytes) "Byte-array HLS content was not recognized."
Assert-True (Test-HlsPlaylistContent -Content "#EXTM3U`n") "String HLS content was not recognized."
Assert-True (-not (Test-HlsPlaylistContent -Content "not a playlist")) "Invalid HLS content was accepted."

$native = Invoke-NativeCapture -FilePath $env:ComSpec -Arguments '/d /s /c "echo capture-error 1>&2 & exit /b 7"'
Assert-True ($native.ExitCode -eq 7) "Native process exit code was not captured."
Assert-True ($native.Stderr -match "capture-error") "Native process stderr was not captured."

$channels = @(1..10 | ForEach-Object {
    [pscustomobject]@{
        number = $_
        slug = "cctv$_"
        name = "CCTV-$_"
        preferred_protocol = "hls"
        hls_url = "http://127.0.0.1:8080/live-hls/live/cctv$_/index.m3u8"
    }
})
$configIssues = @(Get-LiveConfigIssues -Channels $channels)
Assert-True ($configIssues.Count -eq 0) "A valid CCTV1-10 config was rejected."

$badChannels = @($channels | Select-Object -First 9)
$badChannels += [pscustomobject]@{
    number = 9
    slug = "cctv9"
    name = "duplicate"
    preferred_protocol = "rtsp"
    hls_url = "http://example.com/live.m3u8"
}
$badIssues = @(Get-LiveConfigIssues -Channels $badChannels)
Assert-True ($badIssues.Count -ge 3) "Missing, duplicate and non-HLS config problems were not reported."

$runtime = @(1..10 | ForEach-Object {
    [pscustomobject]@{
        number = $_
        media_path = "/live/cctv$_"
        state = "running"
        path_ready = $true
        hls_ready = $true
        processing_profile = "audio_transcode"
        output_video_codec = "h264"
        output_audio_codec = "aac"
        width = 1920
        height = 1080
        frame_rate = 25
        recent_log = ""
    }
})
$runtimeIssues = @(Get-LiveRuntimeIssues -Streams $runtime)
Assert-True ($runtimeIssues.Count -eq 0) "A healthy runtime set was rejected."

$runtime[0].processing_profile = "video_transcode"
$runtime[1].hls_ready = $false
$runtime[2].output_audio_codec = "mp2"
$runtimeIssues = @(Get-LiveRuntimeIssues -Streams $runtime)
Assert-True ($runtimeIssues.Count -eq 3) "Runtime profile, HLS readiness and AAC errors were not all reported."

$dryResult = & $verifyScript -DryRun -BaseUrl "http://127.0.0.1:8080" | ConvertFrom-Json
Assert-True ($dryResult.mode -eq "dry-run") "DryRun mode was not reported."
Assert-True ($dryResult.runtime_commands_started -eq $false) "DryRun must not make runtime requests."

Write-Host "verify-live-playback tests passed"
