[CmdletBinding()]
param(
    [string]$WorkspaceRoot = (Split-Path -Parent $PSScriptRoot),
    [ValidateRange(1, 3600)]
    [int]$PollSeconds = 30,
    [switch]$Once
)

$ErrorActionPreference = "Stop"

function Get-RecordingWatchPollSeconds {
    return 30
}

function Get-EnvFileValue {
    param(
        [Parameter(Mandatory)] [string]$EnvironmentFile,
        [Parameter(Mandatory)] [string]$Name
    )

    if (-not (Test-Path -LiteralPath $EnvironmentFile -PathType Leaf)) { return $null }

    foreach ($line in Get-Content -LiteralPath $EnvironmentFile) {
        $trimmed = $line.Trim()
        if ($trimmed.Length -eq 0 -or $trimmed.StartsWith("#")) { continue }
        if ($trimmed -match ("^(?:export\\s+)?" + [regex]::Escape($Name) + "\\s*=\\s*(.*)$")) {
            $value = $Matches[1].Trim()
            if ($value.Length -ge 2 -and (($value.StartsWith('"') -and $value.EndsWith('"')) -or ($value.StartsWith("'") -and $value.EndsWith("'")))) {
                $value = $value.Substring(1, $value.Length - 2)
            }
            return $value
        }
    }
    return $null
}

function Get-ConfiguredRecordingPath {
    param([Parameter(Mandatory)] [string]$WorkspaceRoot)

    if (-not [string]::IsNullOrWhiteSpace($env:IPTV_RECORDINGS_PATH)) {
        return $env:IPTV_RECORDINGS_PATH.Trim()
    }
    return Get-EnvFileValue -EnvironmentFile (Join-Path $WorkspaceRoot ".env") -Name "IPTV_RECORDINGS_PATH"
}

function Resolve-RecordingDirectory {
    param(
        [Parameter(Mandatory)] [AllowEmptyString()] [string]$Path,
        [scriptblock]$VolumeTypeAction
    )

    if ([string]::IsNullOrWhiteSpace($Path)) { throw "IPTV_RECORDINGS_PATH cannot be empty." }

    try {
        $directory = Get-Item -LiteralPath $Path -Force -ErrorAction Stop
    } catch {
        throw "IPTV_RECORDINGS_PATH could not be resolved: $Path"
    }
    if (-not $directory.PSIsContainer) { throw "IPTV_RECORDINGS_PATH must be a directory." }

    $resolvedPath = $directory.FullName
    $pathRoot = [System.IO.Path]::GetPathRoot($resolvedPath)
    if ([string]::IsNullOrWhiteSpace($pathRoot) -or $resolvedPath.TrimEnd('\\') -eq $pathRoot.TrimEnd('\\')) {
        throw "IPTV_RECORDINGS_PATH must not be a filesystem root."
    }

    if ($null -eq $VolumeTypeAction) {
        try {
            $volumeType = (Get-Volume -FilePath $resolvedPath -ErrorAction Stop).FileSystem
        } catch {
            throw "Unable to determine the filesystem type for IPTV_RECORDINGS_PATH."
        }
    } else {
        $volumeType = & $VolumeTypeAction $resolvedPath
    }
    if ($volumeType -ne "NTFS") { throw "IPTV_RECORDINGS_PATH must be located on an NTFS volume." }

    $probePath = Join-Path $resolvedPath (".iptv-recording-watch-" + [guid]::NewGuid().ToString("N") + ".tmp")
    try {
        [System.IO.File]::WriteAllText($probePath, "recording-watch probe")
    } catch {
        throw "IPTV_RECORDINGS_PATH is not writable."
    } finally {
        if (Test-Path -LiteralPath $probePath -PathType Leaf) {
            Remove-Item -LiteralPath $probePath -Force
        }
    }

    return [pscustomobject]@{ Available = $true; Path = $resolvedPath; Reason = "available" }
}

function Get-RecordingWatchState {
    param([Parameter(Mandatory)] [string]$StatePath)

    if (-not (Test-Path -LiteralPath $StatePath -PathType Leaf)) {
        return [pscustomobject]@{ Known = $false; Available = $null; Path = $null; Reason = "initial" }
    }
    try {
        $state = Get-Content -LiteralPath $StatePath -Raw | ConvertFrom-Json
        $availability = $state.PSObject.Properties["Available"]
        if ($null -eq $availability -or $availability.Value -isnot [bool]) { throw "State does not contain a boolean availability value." }
        return [pscustomobject]@{
            Known = $true
            Available = $availability.Value
            Path = if ($null -ne $state.PSObject.Properties["Path"]) { $state.Path } else { $null }
            Reason = if ($null -ne $state.PSObject.Properties["Reason"]) { $state.Reason } else { $null }
            LastFailure = if ($null -ne $state.PSObject.Properties["LastFailure"]) { $state.LastFailure } else { $null }
            UpdatedAt = if ($null -ne $state.PSObject.Properties["UpdatedAt"]) { $state.UpdatedAt } else { $null }
        }
    } catch {
        return [pscustomobject]@{ Known = $false; Available = $null; Path = $null; Reason = "invalid-state" }
    }
}

function Set-RecordingWatchState {
    param(
        [Parameter(Mandatory)] [string]$StatePath,
        [Parameter(Mandatory)] $State
    )

    $stateDirectory = Split-Path -Parent $StatePath
    [System.IO.Directory]::CreateDirectory($stateDirectory) | Out-Null
    $State | ConvertTo-Json | Set-Content -LiteralPath $StatePath -Encoding UTF8
}

function Get-CanonicalLiteralPath {
    param([Parameter(Mandatory)] [string]$Path)

    try {
        $item = Get-Item -LiteralPath $Path -Force -ErrorAction Stop
        return [System.IO.Path]::GetFullPath($item.FullName).TrimEnd('\\')
    } catch {
        return $null
    }
}

function ConvertTo-RecordingWatchCreationTime {
    param($CreationTime)

    if ($null -eq $CreationTime) { return $null }
    try {
        if ($CreationTime -is [System.DateTimeOffset]) {
            return $CreationTime.ToUniversalTime().ToString("o")
        }
        return ([datetime]$CreationTime).ToUniversalTime().ToString("o")
    } catch {
        return $null
    }
}

function ConvertFrom-WindowsCommandLine {
    param([Parameter(Mandatory)] [string]$CommandLine)

    if ($null -eq ("Iptv.RecordingWatch.CommandLine" -as [type])) {
        Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;

namespace Iptv.RecordingWatch {
    public static class CommandLine {
        [DllImport("shell32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        private static extern IntPtr CommandLineToArgvW(string commandLine, out int argc);

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern IntPtr LocalFree(IntPtr memory);

        public static string[] Parse(string commandLine) {
            int argc;
            IntPtr argv = CommandLineToArgvW(commandLine, out argc);
            if (argv == IntPtr.Zero) { throw new InvalidOperationException("CommandLineToArgvW failed."); }
            try {
                string[] result = new string[argc];
                for (int index = 0; index < argc; index++) {
                    IntPtr value = Marshal.ReadIntPtr(argv, index * IntPtr.Size);
                    result[index] = Marshal.PtrToStringUni(value);
                }
                return result;
            } finally {
                LocalFree(argv);
            }
        }
    }
}
"@
    }
    return [Iptv.RecordingWatch.CommandLine]::Parse($CommandLine)
}

function Test-RecordingWatchProcessDetails {
    param(
        [Parameter(Mandatory)] $Process,
        [Parameter(Mandatory)] [string]$WorkspaceRoot,
        [Parameter(Mandatory)] [string]$ScriptPath,
        [scriptblock]$ArgumentParserAction
    )

    if ([string]::IsNullOrWhiteSpace($Process.ExecutablePath) -or [string]::IsNullOrWhiteSpace($Process.CommandLine)) { return $false }
    $executablePath = Get-CanonicalLiteralPath -Path $Process.ExecutablePath
    if ($null -eq $executablePath -or @("powershell.exe", "pwsh.exe") -notcontains (Split-Path -Leaf $executablePath).ToLowerInvariant()) { return $false }

    if ($null -eq $ArgumentParserAction) { $ArgumentParserAction = { param($line) ConvertFrom-WindowsCommandLine -CommandLine $line } }
    try {
        $arguments = @(& $ArgumentParserAction $Process.CommandLine)
    } catch {
        return $false
    }
    if ($arguments.Count -lt 5) { return $false }

    $expectedWorkspace = Get-CanonicalLiteralPath -Path $WorkspaceRoot
    $expectedScript = Get-CanonicalLiteralPath -Path $ScriptPath
    if ($null -eq $expectedWorkspace -or $null -eq $expectedScript) { return $false }

    $filePath = $null
    $workspacePath = $null
    for ($index = 1; $index -lt $arguments.Count; $index++) {
        switch ($arguments[$index].ToLowerInvariant()) {
            "-noprofile" { continue }
            "-executionpolicy" {
                $index++
                if ($index -ge $arguments.Count -or $arguments[$index] -ine "Bypass") { return $false }
                continue
            }
            "-windowstyle" {
                $index++
                if ($index -ge $arguments.Count -or $arguments[$index] -ine "Hidden") { return $false }
                continue
            }
            "-file" {
                if ($null -ne $filePath) { return $false }
                $index++
                if ($index -ge $arguments.Count) { return $false }
                $filePath = Get-CanonicalLiteralPath -Path $arguments[$index]
                continue
            }
            "-workspaceroot" {
                if ($null -ne $workspacePath) { return $false }
                $index++
                if ($index -ge $arguments.Count) { return $false }
                $workspacePath = Get-CanonicalLiteralPath -Path $arguments[$index]
                continue
            }
            default { return $false }
        }
    }
    return $filePath -ieq $expectedScript -and $workspacePath -ieq $expectedWorkspace
}

function Test-RecordingWatchProcessCommand {
    param(
        [Parameter(Mandatory)] [int]$ProcessId,
        [Parameter(Mandatory)] [string]$WorkspaceRoot,
        [Parameter(Mandatory)] [string]$ScriptPath,
        [scriptblock]$ProcessLookupAction,
        [scriptblock]$ArgumentParserAction
    )

    if ($null -eq $ProcessLookupAction) {
        $ProcessLookupAction = { param($id) Get-CimInstance Win32_Process -Filter "ProcessId = $id" -ErrorAction SilentlyContinue }
    }
    $process = & $ProcessLookupAction $ProcessId
    if ($null -eq $process) { return $false }
    return Test-RecordingWatchProcessDetails -Process $process -WorkspaceRoot $WorkspaceRoot -ScriptPath $ScriptPath -ArgumentParserAction $ArgumentParserAction
}

function Test-RecordingWatchProcessOwnership {
    param(
        [Parameter(Mandatory)] [int]$ProcessId,
        [Parameter(Mandatory)] [string]$WorkspaceRoot,
        [Parameter(Mandatory)] [string]$ScriptPath,
        [Parameter(Mandatory)] $ExpectedCreationTime,
        [scriptblock]$ProcessLookupAction,
        [scriptblock]$ArgumentParserAction
    )

    if ($null -eq $ProcessLookupAction) {
        $ProcessLookupAction = { param($id) Get-CimInstance Win32_Process -Filter "ProcessId = $id" -ErrorAction SilentlyContinue }
    }
    $process = & $ProcessLookupAction $ProcessId
    if ($null -eq $process) { return $false }
    if (-not (Test-RecordingWatchProcessDetails -Process $process -WorkspaceRoot $WorkspaceRoot -ScriptPath $ScriptPath -ArgumentParserAction $ArgumentParserAction)) { return $false }

    $actualCreationTime = ConvertTo-RecordingWatchCreationTime -CreationTime $process.CreationDate
    $expected = ConvertTo-RecordingWatchCreationTime -CreationTime $ExpectedCreationTime
    return $null -ne $actualCreationTime -and $null -ne $expected -and $actualCreationTime -eq $expected
}

function Invoke-WithRecordingWatchStartupMutex {
    param(
        [Parameter(Mandatory)] [string]$WorkspaceRoot,
        [Parameter(Mandatory)] [scriptblock]$Action,
        [ValidateRange(1, 300)] [int]$TimeoutSeconds = 10,
        [scriptblock]$MutexFactoryAction
    )

    $mutexName = Get-RecordingWatchStartupMutexName -WorkspaceRoot $WorkspaceRoot
    if ($null -eq $mutexName) { throw "Cannot acquire the watcher mutex for an unresolved workspace." }
    if ($null -eq $MutexFactoryAction) { $MutexFactoryAction = { param($name) [System.Threading.Mutex]::new($false, $name) } }
    $mutex = & $MutexFactoryAction $mutexName
    $acquired = $false
    try {
        try {
            $acquired = $mutex.WaitOne([TimeSpan]::FromSeconds($TimeoutSeconds))
        } catch [System.Threading.AbandonedMutexException] {
            $acquired = $true
        }
        if (-not $acquired) { throw "Timed out waiting for the workspace recording watcher startup lock." }
        return & $Action
    } finally {
        if ($acquired) { $mutex.ReleaseMutex() }
        if ($null -ne $mutex -and $mutex -is [System.IDisposable]) { $mutex.Dispose() }
    }
}

function Get-RecordingWatchStartupMutexName {
    param([Parameter(Mandatory)] [string]$WorkspaceRoot)

    $workspace = Get-CanonicalLiteralPath -Path $WorkspaceRoot
    if ($null -eq $workspace) { return $null }
    $sha256 = [System.Security.Cryptography.SHA256]::Create()
    try {
        $suffix = ([System.BitConverter]::ToString($sha256.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($workspace)))).Replace("-", "")
    } finally {
        $sha256.Dispose()
    }
    return "Local\IPTV-RecordingWatch-" + $suffix.Substring(0, 16)
}

function Start-WorkspaceRecordingWatch {
    param(
        [Parameter(Mandatory)] [string]$WorkspaceRoot,
        [string]$MetadataPath,
        [scriptblock]$ProcessListAction,
        [scriptblock]$ProcessLookupAction,
        [scriptblock]$StartProcessAction,
        [scriptblock]$StopProcessAction,
        [scriptblock]$MutexFactoryAction
    )

    $workspace = Get-CanonicalLiteralPath -Path $WorkspaceRoot
    if ($null -eq $workspace) { throw "Recording watcher workspace could not be resolved." }
    $watcherScript = Get-CanonicalLiteralPath -Path (Join-Path $workspace "scripts\recording-watch.ps1")
    if ($null -eq $watcherScript) { throw "Recording watcher script could not be resolved." }
    if ([string]::IsNullOrWhiteSpace($MetadataPath)) { $MetadataPath = Join-Path $workspace ".runtime\recording-watch.pid.json" }
    $metadataDirectory = Split-Path -Parent $MetadataPath
    [System.IO.Directory]::CreateDirectory($metadataDirectory) | Out-Null

    if ($null -eq $ProcessListAction) { $ProcessListAction = { Get-CimInstance Win32_Process } }
    if ($null -eq $ProcessLookupAction) { $ProcessLookupAction = { param($id) Get-CimInstance Win32_Process -Filter "ProcessId = $id" -ErrorAction SilentlyContinue } }
    if ($null -eq $StartProcessAction) {
        $StartProcessAction = { param($filePath, $arguments) Start-Process -FilePath $filePath -ArgumentList $arguments -WindowStyle Hidden -PassThru }
    }
    if ($null -eq $StopProcessAction) { $StopProcessAction = { param($id) Stop-Process -Id $id -ErrorAction SilentlyContinue } }

    return Invoke-WithRecordingWatchStartupMutex -WorkspaceRoot $workspace -MutexFactoryAction $MutexFactoryAction -Action {
        $existing = $null
        if (Test-Path -LiteralPath $MetadataPath -PathType Leaf) {
            try { $existing = Get-Content -LiteralPath $MetadataPath -Raw | ConvertFrom-Json } catch { $existing = $null }
        }
        $watcherRunning = $null -ne $existing -and $null -ne $existing.CreationTime -and (Test-RecordingWatchProcessOwnership -ProcessId ([int]$existing.ProcessId) -WorkspaceRoot $workspace -ScriptPath $watcherScript -ExpectedCreationTime $existing.CreationTime -ProcessLookupAction $ProcessLookupAction)
        if (-not $watcherRunning) {
            $runningWatcher = @(& $ProcessListAction) | Where-Object {
                Test-RecordingWatchProcessDetails -Process $_ -WorkspaceRoot $workspace -ScriptPath $watcherScript
            } | Select-Object -First 1
            if ($null -ne $runningWatcher) {
                $existing = [pscustomobject]@{
                    ProcessId = $runningWatcher.ProcessId
                    CreationTime = ConvertTo-RecordingWatchCreationTime -CreationTime $runningWatcher.CreationDate
                }
                $watcherRunning = $null -ne $existing.CreationTime
            }
        }
        $started = $false
        if (-not $watcherRunning) {
            if (Test-Path -LiteralPath $MetadataPath -PathType Leaf) { Remove-Item -LiteralPath $MetadataPath -Force }
            $arguments = '-NoProfile -ExecutionPolicy Bypass -File "{0}" -WorkspaceRoot "{1}"' -f $watcherScript, $workspace
            $watcher = & $StartProcessAction "powershell.exe" $arguments
            if ($null -eq $watcher -or $null -eq $watcher.Id) { throw "Watcher start did not return a process ID." }

            $createdProcess = $null
            for ($attempt = 0; $attempt -lt 20 -and $null -eq $createdProcess; $attempt++) {
                $candidate = & $ProcessLookupAction ([int]$watcher.Id)
                if ($null -ne $candidate -and $null -ne (ConvertTo-RecordingWatchCreationTime -CreationTime $candidate.CreationDate)) { $createdProcess = $candidate } else { Start-Sleep -Milliseconds 100 }
            }
            if ($null -eq $createdProcess) {
                & $StopProcessAction ([int]$watcher.Id)
                throw "Watcher process creation time could not be read; the process was stopped."
            }
            $existing = [pscustomobject]@{
                ProcessId = [int]$watcher.Id
                CreationTime = ConvertTo-RecordingWatchCreationTime -CreationTime $createdProcess.CreationDate
            }
            $started = $true
        }

        [pscustomobject]@{
            ProcessId = $existing.ProcessId
            CreationTime = $existing.CreationTime
            WorkspaceRoot = $workspace
            ScriptPath = $watcherScript
        } | ConvertTo-Json | Set-Content -LiteralPath $MetadataPath -Encoding UTF8
        return [pscustomobject]@{ Started = $started; ProcessId = $existing.ProcessId; MetadataPath = $MetadataPath }
    }
}

function Invoke-RecordingWatchCycle {
    param(
        [Parameter(Mandatory)] [string]$StatePath,
        [Parameter(Mandatory)] $DirectoryStatus,
        [Parameter(Mandatory)] [hashtable]$Commands
    )

    $previous = Get-RecordingWatchState -StatePath $StatePath
    $previousKnown = [bool]$previous.Known
    $wasAvailable = [bool]$previous.Available
    $isAvailable = [bool]$DirectoryStatus.Available

    $transition = if ($isAvailable -and (-not $previousKnown -or -not $wasAvailable)) { "start" } elseif (-not $isAvailable -and (-not $previousKnown -or $wasAvailable)) { "stop" } else { $null }
    if ($null -ne $transition) {
        try {
            if ($transition -eq "start") { & $Commands.Start } else { & $Commands.Stop }
        } catch {
            $failureState = [pscustomobject]@{
                Known = $false
                Available = $null
                Path = $DirectoryStatus.Path
                Reason = "$transition failed: $($_.Exception.Message)"
                LastFailure = $_.Exception.Message
                UpdatedAt = [DateTime]::UtcNow.ToString("o")
            }
            Set-RecordingWatchState -StatePath $StatePath -State $failureState
            return $failureState
        }
    }

    $state = [pscustomobject]@{
        Known = $true
        Available = $isAvailable
        Path = $DirectoryStatus.Path
        Reason = $DirectoryStatus.Reason
        LastFailure = $null
        UpdatedAt = [DateTime]::UtcNow.ToString("o")
    }
    Set-RecordingWatchState -StatePath $StatePath -State $state
    return $state
}

function Start-RecordingServices {
    param([Parameter(Mandatory)] [string]$WorkspaceRoot)

    $baseCompose = Join-Path $WorkspaceRoot "compose.yaml"
    $recordingCompose = Join-Path $WorkspaceRoot "compose.recording.yaml"
    & docker compose -f $baseCompose -f $recordingCompose --profile recording up -d recorder-mediamtx recording-manager
    if ($LASTEXITCODE -ne 0) { throw "Failed to start recording services." }
}

function Stop-RecordingServices {
    param([Parameter(Mandatory)] [string]$WorkspaceRoot)

    $baseCompose = Join-Path $WorkspaceRoot "compose.yaml"
    $recordingCompose = Join-Path $WorkspaceRoot "compose.recording.yaml"
    & docker compose -f $baseCompose -f $recordingCompose --profile recording stop recorder-mediamtx recording-manager
    if ($LASTEXITCODE -ne 0) { throw "Failed to stop recording services." }
}

function Invoke-RecordingWatch {
    param(
        [Parameter(Mandatory)] [string]$WorkspaceRoot,
        [Parameter(Mandatory)] [int]$PollSeconds,
        [switch]$Once
    )

    $workspace = [System.IO.Path]::GetFullPath($WorkspaceRoot)
    $statePath = Join-Path $workspace ".runtime\\recording-watch.state.json"
    $commands = @{
        Start = { Start-RecordingServices -WorkspaceRoot $workspace }
        Stop = { Stop-RecordingServices -WorkspaceRoot $workspace }
    }

    do {
        try {
            $configuredPath = Get-ConfiguredRecordingPath -WorkspaceRoot $workspace
            $directoryStatus = Resolve-RecordingDirectory -Path $configuredPath
            $env:IPTV_RECORDINGS_PATH = $directoryStatus.Path
        } catch {
            $directoryStatus = [pscustomobject]@{ Available = $false; Path = $null; Reason = $_.Exception.Message }
        }

        $state = Invoke-RecordingWatchCycle -StatePath $statePath -DirectoryStatus $directoryStatus -Commands $commands
        Write-Host ("Recording disk {0}: {1}" -f $state.Reason, $(if ($state.Available) { "available" } else { "unavailable" }))
        if (-not $Once) { Start-Sleep -Seconds $PollSeconds }
    } while (-not $Once)
}

if ($MyInvocation.InvocationName -ne ".") {
    Invoke-RecordingWatch -WorkspaceRoot $WorkspaceRoot -PollSeconds $PollSeconds -Once:$Once
}
