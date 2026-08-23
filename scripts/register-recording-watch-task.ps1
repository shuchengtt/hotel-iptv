[CmdletBinding()]
param(
    [string]$WorkspaceRoot = (Split-Path -Parent $PSScriptRoot)
)

$ErrorActionPreference = "Stop"

$workspace = [System.IO.Path]::GetFullPath($WorkspaceRoot).TrimEnd('\\')
$scriptPath = [System.IO.Path]::GetFullPath((Join-Path $workspace "scripts\\recording-watch.ps1"))
if (-not [System.IO.Path]::IsPathRooted($scriptPath) -or -not $scriptPath.StartsWith($workspace + "\\", [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "The recording watcher script must be an absolute path inside this workspace."
}
if (-not (Test-Path -LiteralPath $scriptPath -PathType Leaf)) {
    throw "Recording watcher script was not found: $scriptPath"
}

$hash = [System.Security.Cryptography.SHA256]::Create()
try {
    $workspaceHash = ([System.BitConverter]::ToString($hash.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($workspace)))).Replace("-", "").Substring(0, 12)
} finally {
    $hash.Dispose()
}
$taskName = "IPTV Recording Watch $workspaceHash"
$powershellPath = (Get-Command powershell.exe -ErrorAction Stop).Source
$arguments = '-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "{0}" -WorkspaceRoot "{1}"' -f $scriptPath, $workspace
$action = New-ScheduledTaskAction -Execute $powershellPath -Argument $arguments
$trigger = New-ScheduledTaskTrigger -AtStartup
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew

Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger -Settings $settings -Description "Monitors the recording disk for this IPTV workspace." -Force | Out-Null
Write-Host "Recording watcher scheduled task registered: $taskName"
