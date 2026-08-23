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
        return [pscustomobject]@{ Available = $false; Path = $null; Reason = "initial" }
    }
    try {
        return Get-Content -LiteralPath $StatePath -Raw | ConvertFrom-Json
    } catch {
        return [pscustomobject]@{ Available = $false; Path = $null; Reason = "invalid-state" }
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

function Invoke-RecordingWatchCycle {
    param(
        [Parameter(Mandatory)] [string]$StatePath,
        [Parameter(Mandatory)] $DirectoryStatus,
        [Parameter(Mandatory)] [hashtable]$Commands
    )

    $previous = Get-RecordingWatchState -StatePath $StatePath
    $wasAvailable = [bool]$previous.Available
    $isAvailable = [bool]$DirectoryStatus.Available

    if ($isAvailable -and -not $wasAvailable) {
        & $Commands.Start
    } elseif (-not $isAvailable -and $wasAvailable) {
        & $Commands.Stop
    }

    $state = [pscustomobject]@{
        Available = $isAvailable
        Path = $DirectoryStatus.Path
        Reason = $DirectoryStatus.Reason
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

function Test-WorkspaceOwnedRecordingWatchProcess {
    param(
        [Parameter(Mandatory)] [int]$ProcessId,
        [Parameter(Mandatory)] [string]$WorkspaceRoot,
        [Parameter(Mandatory)] [string]$ScriptPath,
        [scriptblock]$ProcessLookupAction
    )

    if ($null -eq $ProcessLookupAction) {
        $ProcessLookupAction = { param($id) Get-CimInstance Win32_Process -Filter "ProcessId = $id" -ErrorAction SilentlyContinue }
    }
    $process = & $ProcessLookupAction $ProcessId
    if ($null -eq $process -or [string]::IsNullOrWhiteSpace($process.CommandLine)) { return $false }

    $workspace = [System.IO.Path]::GetFullPath($WorkspaceRoot).TrimEnd('\\')
    $script = [System.IO.Path]::GetFullPath($ScriptPath)
    $commandLine = $process.CommandLine
    return $commandLine.IndexOf($workspace, [System.StringComparison]::OrdinalIgnoreCase) -ge 0 -and
        $commandLine.IndexOf($script, [System.StringComparison]::OrdinalIgnoreCase) -ge 0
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
