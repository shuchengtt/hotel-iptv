$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$watcherPath = Join-Path $PSScriptRoot "recording-watch.ps1"
$launcherPath = Join-Path $PSScriptRoot "start-recording-watch.ps1"
$devScriptPath = Join-Path $PSScriptRoot "dev.ps1"
$registrationScriptPath = Join-Path $PSScriptRoot "register-recording-watch-task.ps1"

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

Assert-True ($null -ne (Get-Command Test-RecordingWatchProcessCommand -ErrorAction SilentlyContinue)) "The exact watcher command validator should exist."
Assert-True ($null -ne (Get-Command Test-RecordingWatchProcessOwnership -ErrorAction SilentlyContinue)) "The PID ownership validator should exist."
Assert-True ($null -ne (Get-Command Invoke-WithRecordingWatchStartupMutex -ErrorAction SilentlyContinue)) "The watcher startup mutex helper should exist."
Assert-True ($null -ne (Get-Command Get-RecordingWatchStartupMutexName -ErrorAction SilentlyContinue)) "The watcher mutex name helper should exist."
Assert-True ($null -ne (Get-Command Start-WorkspaceRecordingWatch -ErrorAction SilentlyContinue)) "The common watcher launcher should exist."
Assert-True (Test-Path -LiteralPath $launcherPath -PathType Leaf) "The dedicated watcher launcher script should exist."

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

    $initialUnavailableStatePath = Join-Path $runtimeDirectory "initial-unavailable.state.json"
    $initialUnavailableCalls = [System.Collections.Generic.List[string]]::new()
    $initialUnavailable = Invoke-RecordingWatchCycle -StatePath $initialUnavailableStatePath -DirectoryStatus ([pscustomobject]@{ Available = $false; Path = $null; Reason = "missing" }) -Commands @{
        Start = { throw "start should not run" }
        Stop = { $initialUnavailableCalls.Add("stop") }
    }
    Assert-Equal $initialUnavailableCalls.Count 1 "A missing state with an unavailable disk must stop recording services."
    Assert-Equal $initialUnavailableCalls[0] "stop" "Initial unavailability must converge recording services to stopped."
    Assert-True $initialUnavailable.Known "A successful initial stop must persist a known state."

    $corruptUnavailableStatePath = Join-Path $runtimeDirectory "corrupt-unavailable.state.json"
    Set-Content -LiteralPath $corruptUnavailableStatePath -Value "{not json" -Encoding UTF8
    $corruptUnavailableCalls = [System.Collections.Generic.List[string]]::new()
    Invoke-RecordingWatchCycle -StatePath $corruptUnavailableStatePath -DirectoryStatus ([pscustomobject]@{ Available = $false; Path = $null; Reason = "missing" }) -Commands @{
        Start = { throw "start should not run" }
        Stop = { $corruptUnavailableCalls.Add("stop") }
    } | Out-Null
    Assert-Equal $corruptUnavailableCalls.Count 1 "A corrupt state with an unavailable disk must retry the stop convergence."

    $unknownAvailableStatePath = Join-Path $runtimeDirectory "unknown-available.state.json"
    @{ Reason = "incomplete" } | ConvertTo-Json | Set-Content -LiteralPath $unknownAvailableStatePath -Encoding UTF8
    $unknownAvailableCalls = [System.Collections.Generic.List[string]]::new()
    Invoke-RecordingWatchCycle -StatePath $unknownAvailableStatePath -DirectoryStatus $resolved -Commands @{
        Start = { $unknownAvailableCalls.Add("start") }
        Stop = { throw "stop should not run" }
    } | Out-Null
    Assert-Equal $unknownAvailableCalls.Count 1 "A structurally unknown state with an available disk must start recording services."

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
    $powerShellExecutable = (Get-Command powershell.exe -CommandType Application -ErrorAction Stop).Source
    $creationTime = [datetime]::SpecifyKind([datetime]"2026-08-24T01:02:03", [System.DateTimeKind]::Utc)
    $owned = Test-RecordingWatchProcessOwnership -ProcessId 901 -WorkspaceRoot $root -ScriptPath $expectedScript -ExpectedCreationTime $creationTime -ProcessLookupAction {
        param($processId)
        [pscustomobject]@{
            ExecutablePath = $powerShellExecutable
            CreationDate = $creationTime
            CommandLine = "`"$powerShellExecutable`" -NoProfile -File `"$expectedScript`" -WorkspaceRoot `"$root`""
        }
    }
    Assert-True $owned "A PowerShell watcher with exact canonical arguments and creation time should be accepted."

    $substringImpostor = Test-RecordingWatchProcessOwnership -ProcessId 902 -WorkspaceRoot $root -ScriptPath $expectedScript -ExpectedCreationTime $creationTime -ProcessLookupAction {
        param($processId)
        [pscustomobject]@{
            ExecutablePath = $powerShellExecutable
            CreationDate = $creationTime
            CommandLine = "`"$powerShellExecutable`" -File `"$expectedScript.backup`" -WorkspaceRoot `"$root`""
        }
    }
    Assert-True (-not $substringImpostor) "A substring watcher-path impostor must be rejected."

    $wrongExecutable = Test-RecordingWatchProcessOwnership -ProcessId 903 -WorkspaceRoot $root -ScriptPath $expectedScript -ExpectedCreationTime $creationTime -ProcessLookupAction {
        param($processId)
        [pscustomobject]@{
            ExecutablePath = (Join-Path $env:SystemRoot "System32\\cmd.exe")
            CreationDate = $creationTime
            CommandLine = "cmd.exe /c powershell.exe -File `"$expectedScript`" -WorkspaceRoot `"$root`""
        }
    }
    Assert-True (-not $wrongExecutable) "A non-PowerShell executable must be rejected."

    $wrongArguments = Test-RecordingWatchProcessOwnership -ProcessId 904 -WorkspaceRoot $root -ScriptPath $expectedScript -ExpectedCreationTime $creationTime -ProcessLookupAction {
        param($processId)
        [pscustomobject]@{
            ExecutablePath = $powerShellExecutable
            CreationDate = $creationTime
            CommandLine = "`"$powerShellExecutable`" -File `"$expectedScript`" -WorkspaceRoot `"$root-other`""
        }
    }
    Assert-True (-not $wrongArguments) "A watcher with a different workspace argument must be rejected."

    $reusedPid = Test-RecordingWatchProcessOwnership -ProcessId 905 -WorkspaceRoot $root -ScriptPath $expectedScript -ExpectedCreationTime $creationTime.AddSeconds(1) -ProcessLookupAction {
        param($processId)
        [pscustomobject]@{
            ExecutablePath = $powerShellExecutable
            CreationDate = $creationTime
            CommandLine = "`"$powerShellExecutable`" -File `"$expectedScript`" -WorkspaceRoot `"$root`""
        }
    }
    Assert-True (-not $reusedPid) "A PID whose creation time no longer matches metadata must be rejected."

    $startCalls = [System.Collections.Generic.List[string]]::new()
    $startFailureCommands = @{
        Start = { $startCalls.Add("failed"); throw "start compose failed" }
        Stop = { throw "stop should not run" }
    }
    $failedStart = Invoke-RecordingWatchCycle -StatePath (Join-Path $runtimeDirectory "failed-start.state.json") -DirectoryStatus $resolved -Commands $startFailureCommands
    Assert-True (-not $failedStart.Known) "A failed start must not persist a known availability state."
    Assert-True ($failedStart.LastFailure -like "start compose failed*") "A failed start should be persisted for reporting."
    Assert-True ($failedStart.Reason -like "start failed: start compose failed*") "A failed start should report the Compose error in watcher state."
    Invoke-RecordingWatchCycle -StatePath (Join-Path $runtimeDirectory "failed-start.state.json") -DirectoryStatus $resolved -Commands @{ Start = { $startCalls.Add("retry") }; Stop = {} } | Out-Null
    Assert-Equal $startCalls.Count 2 "The next poll must retry a failed start transition."

    $failedStopState = Join-Path $runtimeDirectory "failed-stop.state.json"
    Invoke-RecordingWatchCycle -StatePath $failedStopState -DirectoryStatus $resolved -Commands @{ Start = {}; Stop = {} } | Out-Null
    $stopCalls = [System.Collections.Generic.List[string]]::new()
    $failedStop = Invoke-RecordingWatchCycle -StatePath $failedStopState -DirectoryStatus $missing -Commands @{
        Start = { throw "start should not run" }
        Stop = { $stopCalls.Add("failed"); throw "stop compose failed" }
    }
    Assert-True (-not $failedStop.Known) "A failed stop must not persist a known availability state."
    Assert-True ($failedStop.LastFailure -like "stop compose failed*") "A failed stop should be persisted for reporting."
    Assert-True ($failedStop.Reason -like "stop failed: stop compose failed*") "A failed stop should report the Compose error in watcher state."
    Invoke-RecordingWatchCycle -StatePath $failedStopState -DirectoryStatus $missing -Commands @{ Start = {}; Stop = { $stopCalls.Add("retry") } } | Out-Null
    Assert-Equal $stopCalls.Count 2 "The next poll must retry a failed stop transition."

    $lockHeld = [pscustomobject]@{ Released = $false }
    $lockHeld | Add-Member -MemberType ScriptMethod -Name WaitOne -Value { param($timeout) $false }
    $lockHeld | Add-Member -MemberType ScriptMethod -Name ReleaseMutex -Value { $this.Released = $true }
    $lockHeld | Add-Member -MemberType ScriptMethod -Name Dispose -Value { }
    $launches = 0
    Assert-Throws {
        Invoke-WithRecordingWatchStartupMutex -WorkspaceRoot $root -MutexFactoryAction { param($name) $lockHeld } -Action { $launches++ }
    } "A held workspace mutex must fail closed."
    Assert-Equal $launches 0 "A concurrent holder must prevent duplicate watcher launch work."
    Assert-True (-not $lockHeld.Released) "A mutex that was not acquired must not be released by this process."

    $lockNameCapture = [System.Collections.Generic.List[string]]::new()
    $lockAvailable = [pscustomobject]@{ Released = $false }
    $lockAvailable | Add-Member -MemberType ScriptMethod -Name WaitOne -Value { param($timeout) $true }
    $lockAvailable | Add-Member -MemberType ScriptMethod -Name ReleaseMutex -Value { $this.Released = $true }
    $lockAvailable | Add-Member -MemberType ScriptMethod -Name Dispose -Value { }
    Invoke-WithRecordingWatchStartupMutex -WorkspaceRoot $root -MutexFactoryAction {
        param($name)
        $lockNameCapture.Add($name)
        $lockAvailable
    } -Action {} | Out-Null
    $expectedMutexName = Get-RecordingWatchStartupMutexName -WorkspaceRoot $root
    Assert-Equal $lockNameCapture.Count 1 "The mutex factory should receive exactly one name."
    Assert-Equal $lockNameCapture[0] $expectedMutexName "The mutex factory should receive the exact workspace mutex name."
    Assert-True ($lockNameCapture[0] -match '^Local\\IPTV-RecordingWatch-[0-9A-F]{16}$') "The mutex name must contain exactly one Local namespace separator."
    Assert-True $lockAvailable.Released "An acquired mutex must be released."

    $launcherMetadataPath = Join-Path $runtimeDirectory "launcher-watch.pid.json"
    $launcherStarts = [System.Collections.Generic.List[string]]::new()
    $launcherCreation = [datetime]::SpecifyKind([datetime]"2026-08-24T02:03:04", [System.DateTimeKind]::Utc)
    $launcherState = [pscustomobject]@{ Process = $null }
    $launcherProcessLookup = {
        param($processId)
        $launcherState.Process
    }
    $launcherProcessList = { @() }
    $launcherMutex = [pscustomobject]@{ Released = $false }
    $launcherMutex | Add-Member -MemberType ScriptMethod -Name WaitOne -Value { param($timeout) $true }
    $launcherMutex | Add-Member -MemberType ScriptMethod -Name ReleaseMutex -Value { $this.Released = $true }
    $launcherMutex | Add-Member -MemberType ScriptMethod -Name Dispose -Value { }
    $firstLaunch = Start-WorkspaceRecordingWatch -WorkspaceRoot $root -MetadataPath $launcherMetadataPath -ProcessListAction $launcherProcessList -ProcessLookupAction $launcherProcessLookup -MutexFactoryAction { param($name) $launcherMutex } -StartProcessAction {
        param($filePath, $arguments)
        $launcherStarts.Add("$filePath|$arguments")
        $launcherState.Process = [pscustomobject]@{
            ProcessId = 777
            ExecutablePath = $powerShellExecutable
            CreationDate = $launcherCreation
            CommandLine = "`"$powerShellExecutable`" -NoProfile -ExecutionPolicy Bypass -File `"$expectedScript`" -WorkspaceRoot `"$root`""
        }
        [pscustomobject]@{ Id = 777 }
    }
    Assert-True $firstLaunch.Started "The common launcher should start the watcher when no owned process exists."
    Assert-Equal $launcherStarts.Count 1 "The common launcher should issue one hidden watcher launch."
    Assert-True ($launcherStarts[0] -like "powershell.exe|-NoProfile -ExecutionPolicy Bypass -File *") "The common launcher should start only the watcher with the expected PowerShell arguments."
    $secondLaunch = Start-WorkspaceRecordingWatch -WorkspaceRoot $root -MetadataPath $launcherMetadataPath -ProcessListAction $launcherProcessList -ProcessLookupAction $launcherProcessLookup -MutexFactoryAction { param($name) $launcherMutex } -StartProcessAction { throw "duplicate launch" }
    Assert-True (-not $secondLaunch.Started) "The common launcher should reuse owned PID metadata under the same mutex."
    Assert-Equal $launcherStarts.Count 1 "A second caller must not bypass metadata or start a duplicate watcher."
    $storedLauncherMetadata = Get-Content -LiteralPath $launcherMetadataPath -Raw | ConvertFrom-Json
    Assert-Equal $storedLauncherMetadata.CreationTime (ConvertTo-RecordingWatchCreationTime -CreationTime $launcherCreation) "The shared launcher must persist the process creation time."

    $devScript = Get-Content -LiteralPath $devScriptPath -Raw
    $registrationScript = Get-Content -LiteralPath $registrationScriptPath -Raw
    Assert-True ($devScript -match 'start-recording-watch\.ps1') "Development startup must invoke the common launcher."
    Assert-True ($registrationScript -match 'start-recording-watch\.ps1') "The scheduled task action must target the common launcher."
    Assert-True (-not ($registrationScript -match 'Join-Path \$workspace "scripts\\\\recording-watch\.ps1"')) "The scheduled task must not invoke recording-watch.ps1 directly."

    Write-Host "recording-watch tests passed"
} finally {
    if (Test-Path -LiteralPath $testRoot) {
        Remove-Item -LiteralPath $testRoot -Recurse -Force
    }
}
