$ErrorActionPreference = "Stop"
$scriptPath = Join-Path $PSScriptRoot "load-test-hls.ps1"

function Assert-True([bool]$Condition, [string]$Message) {
    if (-not $Condition) { throw $Message }
}

$result = & $scriptPath -Sessions 100 -DurationMinutes 30 -DryRun | ConvertFrom-Json
Assert-True ($result.mode -eq "dry-run") "DryRun mode was not reported."
Assert-True ($result.runtime_commands_started -eq $false) "DryRun must not start runtime commands."
Assert-True ($result.sessions -eq 100) "Default acceptance session count was not preserved."
Assert-True ($result.duration_minutes -eq 30) "Default acceptance duration was not preserved."

. $scriptPath -NoRun
$largeByteDelta = Get-NonNegativeByteDelta -FinalBytes 5000000000 -InitialBytes 819969592
Assert-True ($largeByteDelta -eq 4180030408) "Large network byte deltas must remain Int64 values."
$successReport = [pscustomobject]@{ failed_sessions = 0; media_bytes = 1024 }
$failedReport = [pscustomobject]@{ failed_sessions = 1; media_bytes = 1024 }
Assert-True ((Resolve-HlsClientExitCode -ProcessExitCode $null -ClientReport $successReport) -eq 0) "Successful report fallback was rejected."
Assert-True ((Resolve-HlsClientExitCode -ProcessExitCode $null -ClientReport $failedReport) -eq 1) "Failed report fallback was accepted."
Assert-True ((Resolve-HlsClientExitCode -ProcessExitCode 7 -ClientReport $successReport) -eq 7) "A real process exit code was not preserved."
$healthySample = [pscustomobject]@{
    containers = @(
        [pscustomobject]@{ Name = "iptv-api-1"; CPUPerc = "25.0%"; MemPerc = "10.0%" },
        [pscustomobject]@{ Name = "iptv-mediamtx-1"; CPUPerc = "35.0%"; MemPerc = "12.0%" }
    )
    restart_counts = [pscustomobject]@{ postgres = 0; mediamtx = 0; api = 0; nginx = 0 }
}
$healthyAcceptance = Test-HlsAcceptance -ClientExitCode 0 -Samples @($healthySample) `
    -HostReceivedBytes 100000000 -ElapsedSeconds 60 -ActiveLinkBps 1000000000
Assert-True ($healthyAcceptance.passed -eq $true) "Healthy load metrics were rejected."
$missingSamples = Test-HlsAcceptance -ClientExitCode 0 -Samples @() `
    -HostReceivedBytes 100000000 -ElapsedSeconds 60 -ActiveLinkBps 1000000000
Assert-True ($missingSamples.passed -eq $false) "Missing resource samples were accepted."
$missingLinkRate = Test-HlsAcceptance -ClientExitCode 0 -Samples @($healthySample) `
    -HostReceivedBytes 100000000 -ElapsedSeconds 60 -ActiveLinkBps 0
Assert-True ($missingLinkRate.passed -eq $false) "Missing active link rate was accepted."
$missingRequiredContainer = Test-HlsAcceptance -ClientExitCode 0 -Samples @($healthySample) `
    -HostReceivedBytes 100000000 -ElapsedSeconds 60 -ActiveLinkBps 1000000000 `
    -RequiredContainerNames @("iptv-api-1", "iptv-nginx-1")
Assert-True ($missingRequiredContainer.passed -eq $false) "Missing required container telemetry was accepted."
$partialRestartSample = [pscustomobject]@{
    containers = $healthySample.containers
    restart_counts = [pscustomobject]@{ postgres = 0 }
}
$partialRestartAcceptance = Test-HlsAcceptance -ClientExitCode 0 -Samples @($partialRestartSample) `
    -HostReceivedBytes 100000000 -ElapsedSeconds 60 -ActiveLinkBps 1000000000 `
    -RequiredRestartNames @("postgres", "mediamtx", "api", "nginx")
Assert-True ($partialRestartAcceptance.passed -eq $false) "Partial restart telemetry was accepted."
$invalidMetricSample = [pscustomobject]@{
    containers = @([pscustomobject]@{ Name = "iptv-api-1"; CPUPerc = $null; MemPerc = "unknown" })
    restart_counts = $healthySample.restart_counts
}
$invalidMetricAcceptance = Test-HlsAcceptance -ClientExitCode 0 -Samples @($invalidMetricSample) `
    -HostReceivedBytes 100000000 -ElapsedSeconds 60 -ActiveLinkBps 1000000000 `
    -RequiredContainerNames @("iptv-api-1")
Assert-True ($invalidMetricAcceptance.passed -eq $false) "Invalid CPU or memory telemetry was accepted."
$nonFiniteMetricSample = [pscustomobject]@{
    containers = @([pscustomobject]@{ Name = "iptv-api-1"; CPUPerc = "NaN"; MemPerc = "-1%" })
    restart_counts = $healthySample.restart_counts
}
$nonFiniteMetricAcceptance = Test-HlsAcceptance -ClientExitCode 0 -Samples @($nonFiniteMetricSample) `
    -HostReceivedBytes 100000000 -ElapsedSeconds 60 -ActiveLinkBps 1000000000 `
    -RequiredContainerNames @("iptv-api-1")
Assert-True ($nonFiniteMetricAcceptance.passed -eq $false) "Non-finite or negative resource telemetry was accepted."
$nullRestartSample = [pscustomobject]@{
    containers = $healthySample.containers
    restart_counts = [pscustomobject]@{ postgres = 0; mediamtx = 0; api = $null; nginx = 0 }
}
$nullRestartAcceptance = Test-HlsAcceptance -ClientExitCode 0 -Samples @($nullRestartSample) `
    -HostReceivedBytes 100000000 -ElapsedSeconds 60 -ActiveLinkBps 1000000000 `
    -RequiredRestartNames @("postgres", "mediamtx", "api", "nginx")
Assert-True ($nullRestartAcceptance.passed -eq $false) "Null restart telemetry was accepted."
$orderedRestartSample = [pscustomobject]@{
    containers = $healthySample.containers
    restart_counts = [ordered]@{ postgres = 0; mediamtx = 0; api = 0; nginx = 0 }
}
Assert-True ((Test-HlsAcceptance -ClientExitCode 0 -Samples @($orderedRestartSample) `
    -HostReceivedBytes 0 -ElapsedSeconds 60 -ActiveLinkBps 1000000000).passed -eq $true) `
    "Runtime OrderedDictionary restart counts were not accepted."
$restartSample = [pscustomobject]@{
    containers = $healthySample.containers
    restart_counts = [pscustomobject]@{ postgres = 0; mediamtx = 1; api = 0; nginx = 0 }
}
Assert-True ((Test-HlsAcceptance -ClientExitCode 0 -Samples @($restartSample) `
    -HostReceivedBytes 0 -ElapsedSeconds 60 -ActiveLinkBps 1000000000).passed -eq $false) `
    "A container restart was accepted."
$overloadedSample = [pscustomobject]@{
    containers = @([pscustomobject]@{ Name = "iptv-api-1"; CPUPerc = "81.0%"; MemPerc = "82.0%" })
    restart_counts = $healthySample.restart_counts
}
$overloaded = Test-HlsAcceptance -ClientExitCode 0 -Samples @($overloadedSample) `
    -HostReceivedBytes 6000000000 -ElapsedSeconds 60 -ActiveLinkBps 1000000000
Assert-True ($overloaded.passed -eq $false) "Resource threshold violations were accepted."
Assert-True ($overloaded.issues.Count -ge 3) "CPU, memory, and network violations were not reported."
$urls = Get-HlsChannelUrls -BaseUrl "http://127.0.0.1:8080" -ChannelCount 10
Assert-True ($urls.Count -eq 10) "Ten HLS URLs were not generated."
Assert-True ($urls[0] -eq "http://127.0.0.1:8080/live-hls/live/cctv1/index.m3u8") "First HLS URL is incorrect."
Assert-True ($urls[9] -eq "http://127.0.0.1:8080/live-hls/live/cctv10/index.m3u8") "Last HLS URL is incorrect."

Write-Host "load-test-hls tests passed"
