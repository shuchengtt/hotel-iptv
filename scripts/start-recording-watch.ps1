[CmdletBinding()]
param(
    [string]$WorkspaceRoot = (Split-Path -Parent $PSScriptRoot)
)

$ErrorActionPreference = "Stop"
$workspace = [System.IO.Path]::GetFullPath($WorkspaceRoot)
$watcherScript = Join-Path $PSScriptRoot "recording-watch.ps1"
if (-not (Test-Path -LiteralPath $watcherScript -PathType Leaf)) {
    throw "Recording watcher script was not found: $watcherScript"
}

. $watcherScript
$result = Start-WorkspaceRecordingWatch -WorkspaceRoot $workspace
if ($result.Started) {
    Write-Host "录像磁盘监控已启动。"
} else {
    Write-Host "录像磁盘监控已在运行。"
}
