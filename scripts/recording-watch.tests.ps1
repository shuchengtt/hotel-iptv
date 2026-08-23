$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$watcherPath = Join-Path $PSScriptRoot "recording-watch.ps1"

function Assert-True {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw "Assertion failed: $Message" }
}

function Assert-Equal {
    param($Actual, $Expected, [string]$Message)
    if ($Actual -ne $Expected) { throw "Assertion failed: $Message. Expected '$Expected', got '$Actual'." }
}

function Assert-Throws {
    param([scriptblock]$Action, [string]$Message)
    $threw = $false
    try { & $Action } catch { $threw = $true }
    Assert-True $threw $Message
}

if (-not (Test-Path -LiteralPath $watcherPath -PathType Leaf)) {
    throw "Recording watcher script should exist before its behavior can be tested."
}

. $watcherPath

$testRoot = Join-Path ([System.IO.Path]::GetTempPath()) ("iptv-recording-watch-tests-" + [guid]::NewGuid().ToString("N"))
$literalDirectory = Join-Path $testRoot "recordings[watch]"
$runtimeDirectory = Join-Path $testRoot ".runtime"
[System.IO.Directory]::CreateDirectory($literalDirectory) | Out-Null
[System.IO.Directory]::CreateDirectory($runtimeDirectory) | Out-Null

try {
    $resolved = Resolve-RecordingDirectory -Path $literalDirectory -VolumeTypeAction { param($path) "NTFS" }
    Assert-True $resolved.Available "A writable NTFS directory with literal brackets should be available."
    Assert-Equal $resolved.Path (Resolve-Path -LiteralPath $literalDirectory).ProviderPath "The recording path should resolve through LiteralPath."
    Assert-Equal (Get-RecordingWatchPollSeconds) 30 "The default polling interval should be 30 seconds."

    Assert-Throws { Resolve-RecordingDirectory -Path "" } "An empty recording path must be rejected."
    Assert-Throws { Resolve-RecordingDirectory -Path ([System.IO.Path]::GetPathRoot($testRoot)) } "A root recording path must be rejected."
    Assert-Throws { Resolve-RecordingDirectory -Path (Join-Path $testRoot "missing") } "An unresolved recording path must be rejected."
    Assert-Throws { Resolve-RecordingDirectory -Path $literalDirectory -VolumeTypeAction { param($path) "FAT32" } } "A non-NTFS recording directory must be rejected."

    $statePath = Join-Path $runtimeDirectory "recording-watch.state.json"
    $calls = [System.Collections.Generic.List[string]]::new()
    $commands = @{
        Start = { $calls.Add("start") }
        Stop = { $calls.Add("stop") }
    }

    Invoke-RecordingWatchCycle -StatePath $statePath -DirectoryStatus $resolved -Commands $commands | Out-Null
    Assert-Equal $calls.Count 1 "An available disk should start recording services."
    Assert-Equal $calls[0] "start" "Availability should start the recording services."

    Invoke-RecordingWatchCycle -StatePath $statePath -DirectoryStatus $resolved -Commands $commands | Out-Null
    Assert-Equal $calls.Count 1 "An unchanged available disk must not repeat Compose calls."

    $missing = [pscustomobject]@{ Available = $false; Path = $resolved.Path; Reason = "missing" }
    Invoke-RecordingWatchCycle -StatePath $statePath -DirectoryStatus $missing -Commands $commands | Out-Null
    Assert-Equal $calls.Count 2 "A disk becoming unavailable should stop recording services."
    Assert-Equal $calls[1] "stop" "Disk loss should stop only recording services."

    Invoke-RecordingWatchCycle -StatePath $statePath -DirectoryStatus $missing -Commands $commands | Out-Null
    Assert-Equal $calls.Count 2 "An unchanged unavailable disk must not repeat Compose calls."

    Invoke-RecordingWatchCycle -StatePath $statePath -DirectoryStatus $resolved -Commands $commands | Out-Null
    Assert-Equal $calls.Count 3 "A recovered disk should restart recording services."
    Assert-Equal $calls[2] "start" "Disk recovery should start recording services."

    $expectedScript = Join-Path $root "scripts\recording-watch.ps1"
    $owned = Test-WorkspaceOwnedRecordingWatchProcess -ProcessId 901 -WorkspaceRoot $root -ScriptPath $expectedScript -ProcessLookupAction {
        param($processId)
        [pscustomobject]@{ CommandLine = "powershell.exe -File `"$expectedScript`" -WorkspaceRoot `"$root`"" }
    }
    Assert-True $owned "A watcher command line rooted in this workspace should be accepted."

    $foreign = Test-WorkspaceOwnedRecordingWatchProcess -ProcessId 902 -WorkspaceRoot $root -ScriptPath $expectedScript -ProcessLookupAction {
        param($processId)
        [pscustomobject]@{ CommandLine = "powershell.exe -File C:\\other\\recording-watch.ps1 -WorkspaceRoot C:\\other" }
    }
    Assert-True (-not $foreign) "A watcher command line outside this workspace must be rejected."

    Write-Host "recording-watch tests passed"
} finally {
    if (Test-Path -LiteralPath $testRoot) {
        Remove-Item -LiteralPath $testRoot -Recurse -Force
    }
}
