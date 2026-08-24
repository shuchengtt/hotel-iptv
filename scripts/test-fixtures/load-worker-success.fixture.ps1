param(
    [Parameter(Mandatory)][ValidateRange(0, 10000)][int]$DelayMilliseconds
)

Start-Sleep -Milliseconds $DelayMilliseconds
exit 0
