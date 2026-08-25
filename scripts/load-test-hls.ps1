param(
    [ValidateRange(1, 1000)][int]$Sessions = 100,
    [ValidateRange(1, 1440)][int]$DurationMinutes = 30,
    [string]$BaseUrl = "http://127.0.0.1:8080",
    [string]$ComposeProject = "iptv",
    [ValidateRange(1, 100)][int]$ChannelCount = 10,
    [string]$OutputDirectory = "",
    [switch]$DryRun,
    [switch]$NoRun
)

$ErrorActionPreference = "Stop"

function Get-HlsChannelUrls {
    param([string]$BaseUrl, [int]$ChannelCount = 10)
    $root = $BaseUrl.TrimEnd("/")
    return @(1..$ChannelCount | ForEach-Object { "$root/live-hls/live/cctv$_/index.m3u8" })
}

function Resolve-HlsClientExitCode {
    param($ProcessExitCode, $ClientReport)
    if ($null -ne $ProcessExitCode) { return [int]$ProcessExitCode }
    if (
        $null -ne $ClientReport -and
        [int]$ClientReport.failed_sessions -eq 0 -and
        [long]$ClientReport.media_bytes -gt 0
    ) { return 0 }
    return 1
}

function Get-NonNegativeByteDelta {
    param([long]$FinalBytes, [long]$InitialBytes)
    $delta = $FinalBytes - $InitialBytes
    if ($delta -lt 0L) { return 0L }
    return [long]$delta
}

function Convert-PercentValue {
    param($Value)
    if ($null -eq $Value) { return $null }
    $text = ([string]$Value).Trim().TrimEnd("%")
    $parsed = 0.0
    if (
        [double]::TryParse($text, [ref]$parsed) -and
        -not [double]::IsNaN($parsed) -and
        -not [double]::IsInfinity($parsed) -and
        $parsed -ge 0.0
    ) { return $parsed }
    return $null
}

function Get-RestartCountEntries {
    param($RestartCounts)
    if ($RestartCounts -is [System.Collections.IDictionary]) {
        return @($RestartCounts.Keys | ForEach-Object {
            [pscustomobject]@{ Name = [string]$_; Value = $RestartCounts[$_] }
        })
    }
    return @($RestartCounts.psobject.Properties | Where-Object {
        $_.MemberType -in @("NoteProperty", "Property")
    })
}

function Test-HlsAcceptance {
    param(
        [int]$ClientExitCode,
        [object[]]$Samples,
        [long]$HostReceivedBytes,
        [double]$ElapsedSeconds,
        [double]$ActiveLinkBps,
        [string[]]$RequiredContainerNames = @(),
        [string[]]$RequiredRestartNames = @()
    )
    $issues = [System.Collections.Generic.List[string]]::new()
    if ($ClientExitCode -ne 0) { $issues.Add("HLS client reported failed sessions.") }
    if (@($Samples).Count -eq 0) { $issues.Add("Resource telemetry samples are missing.") }
    $peakCpu = 0.0
    $peakMemory = 0.0
    $observedRestartNames = [System.Collections.Generic.HashSet[string]]::new(
        [System.StringComparer]::OrdinalIgnoreCase
    )
    $observedContainerNames = [System.Collections.Generic.HashSet[string]]::new(
        [System.StringComparer]::OrdinalIgnoreCase
    )
    foreach ($sample in @($Samples)) {
        $restartEntries = @(Get-RestartCountEntries $sample.restart_counts)
        foreach ($property in $restartEntries) {
            [void]$observedRestartNames.Add([string]$property.Name)
            $restartCount = 0
            $validRestartCount = $null -ne $property.Value -and
                [int]::TryParse(([string]$property.Value), [ref]$restartCount) -and
                $restartCount -ge 0
            if (-not $validRestartCount) {
                $message = "Container $($property.Name) restart telemetry is invalid."
                if (-not $issues.Contains($message)) { $issues.Add($message) }
            } elseif ($restartCount -ne 0) {
                $message = "Container $($property.Name) restart count is $restartCount."
                if (-not $issues.Contains($message)) { $issues.Add($message) }
            }
        }
        foreach ($container in @($sample.containers)) {
            if ($RequiredContainerNames.Count -gt 0 -and $container.Name -notin $RequiredContainerNames) {
                continue
            }
            [void]$observedContainerNames.Add([string]$container.Name)
            $cpu = Convert-PercentValue $container.CPUPerc
            $memory = Convert-PercentValue $container.MemPerc
            if ($null -eq $cpu) {
                $issues.Add("CPU telemetry for container $($container.Name) is invalid.")
            } else {
                $peakCpu = [math]::Max($peakCpu, $cpu)
            }
            if ($null -eq $memory) {
                $issues.Add("Memory telemetry for container $($container.Name) is invalid.")
            } else {
                $peakMemory = [math]::Max($peakMemory, $memory)
            }
        }
    }
    if ($RequiredRestartNames.Count -gt 0) {
        foreach ($name in $RequiredRestartNames) {
            if (-not $observedRestartNames.Contains($name)) {
                $issues.Add("Restart telemetry for required service $name is missing.")
            }
        }
    } elseif ($observedRestartNames.Count -eq 0) {
        $issues.Add("Container restart telemetry is missing.")
    }
    if ($RequiredContainerNames.Count -gt 0) {
        foreach ($name in $RequiredContainerNames) {
            if (-not $observedContainerNames.Contains($name)) {
                $issues.Add("Resource telemetry for required container $name is missing.")
            }
        }
    } elseif ($observedContainerNames.Count -eq 0) {
        $issues.Add("Container CPU and memory telemetry is missing.")
    }
    if ($peakCpu -gt 80.0) { $issues.Add("Peak container CPU exceeded 80 percent.") }
    if ($peakMemory -gt 80.0) { $issues.Add("Peak container memory exceeded 80 percent.") }
    $networkUtilization = $null
    if ($ActiveLinkBps -le 0) {
        $issues.Add("Active network link rate telemetry is missing.")
    } elseif ($ElapsedSeconds -le 0) {
        $issues.Add("Load test elapsed time is invalid.")
    } else {
        $networkUtilization = [math]::Round(
            (($HostReceivedBytes * 8.0) / $ElapsedSeconds / $ActiveLinkBps) * 100.0,
            3
        )
        if ($networkUtilization -gt 70.0) {
            $issues.Add("Host receive utilization exceeded 70 percent of the active link rate.")
        }
    }
    return [pscustomobject][ordered]@{
        passed = $issues.Count -eq 0
        issues = @($issues)
        peak_container_cpu_percent = [math]::Round($peakCpu, 3)
        peak_container_memory_percent = [math]::Round($peakMemory, 3)
        network_utilization_percent = $networkUtilization
        active_link_bps = [long]$ActiveLinkBps
    }
}

if ($NoRun) { return }

$root = Split-Path -Parent $PSScriptRoot
$urls = Get-HlsChannelUrls -BaseUrl $BaseUrl -ChannelCount $ChannelCount
if ($DryRun) {
    [ordered]@{
        mode = "dry-run"
        runtime_commands_started = $false
        sessions = $Sessions
        duration_minutes = $DurationMinutes
        urls = $urls
    } | ConvertTo-Json -Depth 4
    return
}

if ([string]::IsNullOrWhiteSpace($OutputDirectory)) {
    $OutputDirectory = Join-Path $root "artifacts\hls-load-test"
}
$OutputDirectory = [System.IO.Path]::GetFullPath($OutputDirectory)
New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null
$clientReportPath = Join-Path $OutputDirectory "client-report.json"
$clientStdoutPath = Join-Path $OutputDirectory "client-stdout.log"
$clientStderrPath = Join-Path $OutputDirectory "client-stderr.log"
$reportPath = Join-Path $OutputDirectory "acceptance-report.json"
$previousComposeProject = $env:COMPOSE_PROJECT_NAME
$env:COMPOSE_PROJECT_NAME = $ComposeProject

Push-Location $root
try {
    docker info *> $null
    if ($LASTEXITCODE -ne 0) { throw "Docker Desktop is unavailable." }
    $required = @("postgres", "mediamtx", "api", "nginx")
    $rows = @(docker compose ps --format json | ForEach-Object { $_ | ConvertFrom-Json })
    foreach ($service in $required) {
        $row = $rows | Where-Object { $_.Service -eq $service } | Select-Object -First 1
        if ($null -eq $row -or $row.State -ne "running") { throw "Required service '$service' is not running." }
    }
    $requiredContainerNames = @(
        $rows | Where-Object { $_.Service -in $required } | ForEach-Object { [string]$_.Name }
    )

    $python = (Get-Command python -ErrorAction Stop).Source
    $arguments = @((Join-Path $PSScriptRoot "hls_load_test.py"), "--sessions", "$Sessions", "--duration-seconds", "$($DurationMinutes * 60)", "--output", $clientReportPath)
    foreach ($url in $urls) { $arguments += @("--url", $url) }

    $process = Start-Process -FilePath $python -ArgumentList $arguments -PassThru -WindowStyle Hidden `
        -RedirectStandardOutput $clientStdoutPath -RedirectStandardError $clientStderrPath
    $samples = [System.Collections.Generic.List[object]]::new()
    $initialAdapterBytes = 0L
    Get-NetAdapterStatistics -ErrorAction SilentlyContinue | ForEach-Object { $initialAdapterBytes += [long]$_.ReceivedBytes }
    $activeLinkBps = 0.0
    Get-NetAdapter -Physical -ErrorAction SilentlyContinue |
        Where-Object Status -eq "Up" |
        ForEach-Object { $activeLinkBps = [math]::Max($activeLinkBps, [double]$_.ReceiveLinkSpeed) }
    $startedAt = Get-Date

    while (-not $process.HasExited) {
        $containerStats = @()
        docker stats --no-stream --format "{{json .}}" 2>$null | ForEach-Object {
            try { $containerStats += ($_ | ConvertFrom-Json) } catch { }
        }
        $restartCounts = [ordered]@{}
        foreach ($service in $required) {
            $containerId = (docker compose ps -q $service).Trim()
            $restartCounts[$service] = if ($containerId) { [int](docker inspect --format "{{.RestartCount}}" $containerId) } else { -1 }
        }
        $receivedBytes = 0L
        Get-NetAdapterStatistics -ErrorAction SilentlyContinue | ForEach-Object { $receivedBytes += [long]$_.ReceivedBytes }
        $samples.Add([ordered]@{
            timestamp = (Get-Date).ToString("o")
            elapsed_seconds = [math]::Round(((Get-Date) - $startedAt).TotalSeconds, 1)
            host_received_bytes = $receivedBytes
            containers = $containerStats
            restart_counts = $restartCounts
        })
        if (-not $process.WaitForExit(30000)) { $process.Refresh() }
    }
    $process.WaitForExit()
    $finalAdapterBytes = 0L
    Get-NetAdapterStatistics -ErrorAction SilentlyContinue | ForEach-Object { $finalAdapterBytes += [long]$_.ReceivedBytes }
    $client = if (Test-Path $clientReportPath) { Get-Content $clientReportPath -Raw | ConvertFrom-Json } else { $null }
    $process.Refresh()
    $clientExitCode = Resolve-HlsClientExitCode -ProcessExitCode $process.ExitCode -ClientReport $client
    $hostReceivedBytes = Get-NonNegativeByteDelta -FinalBytes $finalAdapterBytes -InitialBytes $initialAdapterBytes
    $elapsedSeconds = if ($null -ne $client) { [double]$client.elapsed_seconds } else { ((Get-Date) - $startedAt).TotalSeconds }
    $acceptance = Test-HlsAcceptance -ClientExitCode $clientExitCode -Samples @($samples) `
        -HostReceivedBytes $hostReceivedBytes -ElapsedSeconds $elapsedSeconds `
        -ActiveLinkBps $activeLinkBps -RequiredContainerNames $requiredContainerNames `
        -RequiredRestartNames $required
    $result = [ordered]@{
        mode = "runtime"
        runtime_commands_started = $true
        started_at = $startedAt.ToString("o")
        finished_at = (Get-Date).ToString("o")
        sessions = $Sessions
        duration_minutes = $DurationMinutes
        client_exit_code = $clientExitCode
        host_received_bytes = $hostReceivedBytes
        acceptance = $acceptance
        samples = $samples
        client = $client
    }
    $result | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $reportPath -Encoding UTF8
    $result | ConvertTo-Json -Depth 6
    if (-not $acceptance.passed) { throw "HLS acceptance failed. See $reportPath" }
} finally {
    $env:COMPOSE_PROJECT_NAME = $previousComposeProject
    Pop-Location
}
