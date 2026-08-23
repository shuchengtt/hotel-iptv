$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    $watcherScript = Join-Path $PSScriptRoot "recording-watch.ps1"
    $watcherMetadataPath = Join-Path $root ".runtime\\recording-watch.pid.json"
    . $watcherScript
    if (Test-Path -LiteralPath $watcherMetadataPath -PathType Leaf) {
        $metadata = Get-Content -LiteralPath $watcherMetadataPath -Raw | ConvertFrom-Json
        $owned = $null -ne $metadata.CreationTime -and (Test-RecordingWatchProcessOwnership -ProcessId ([int]$metadata.ProcessId) -WorkspaceRoot $root -ScriptPath $watcherScript -ExpectedCreationTime $metadata.CreationTime)
        if ($owned) {
            $stillOwned = Test-RecordingWatchProcessOwnership -ProcessId ([int]$metadata.ProcessId) -WorkspaceRoot $root -ScriptPath $watcherScript -ExpectedCreationTime $metadata.CreationTime
            if ($stillOwned) {
                Stop-Process -Id ([int]$metadata.ProcessId) -ErrorAction Stop
                Remove-Item -LiteralPath $watcherMetadataPath -Force
                Write-Host "录像磁盘监控已停止。"
            } else {
                Write-Warning "录像磁盘监控 PID 在停止前未通过复验，未停止该进程。"
            }
        } else {
            Write-Warning "录像磁盘监控 PID 不属于当前工作区，未停止该进程。"
        }
    }

    $configuredPath = Get-ConfiguredRecordingPath -WorkspaceRoot $root
    if ([string]::IsNullOrWhiteSpace($configuredPath)) {
        Write-Warning "未配置 IPTV_RECORDINGS_PATH，未调用 Compose 停止录像服务。"
    } else {
        $env:IPTV_RECORDINGS_PATH = $configuredPath
        docker compose -f compose.yaml -f compose.recording.yaml --profile recording stop recorder-mediamtx recording-manager
        if ($LASTEXITCODE -ne 0) { throw "录像服务停止失败。" }
        Write-Host "录像服务已停止；直播 MediaMTX、API 和 Nginx 未受影响。"
    }
} finally {
    Pop-Location
}
