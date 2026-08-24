param(
    [Parameter(Mandatory)][ValidateRange(0, 10000)][int]$DelayMilliseconds,
    [Parameter(Mandatory)][ValidateRange(1, 255)][int]$ExitCode,
    [string]$ReadyPath
)

if ($ReadyPath) { [System.IO.File]::WriteAllText($ReadyPath, "ready") }
Start-Sleep -Milliseconds $DelayMilliseconds
exit $ExitCode
