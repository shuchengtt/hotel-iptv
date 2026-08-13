$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$failed = $false
Push-Location $root
try {
    docker info *> $null
    if ($LASTEXITCODE -ne 0) { throw "Docker Desktop 未启动或不可用。" }

    $expected = @("postgres", "mediamtx", "api", "nginx")
    $rows = @(docker compose ps --format json | ForEach-Object { $_ | ConvertFrom-Json })
    foreach ($service in $expected) {
        $row = $rows | Where-Object { $_.Service -eq $service } | Select-Object -First 1
        $ok = $null -ne $row -and $row.State -eq "running" -and $row.Health -eq "healthy"
        Write-Host ("{0,-10} {1}" -f $service, $(if ($ok) { "healthy" } else { "unavailable" }))
        if (-not $ok) { $failed = $true }
    }

    try {
        $http = Invoke-WebRequest -UseBasicParsing -Uri "http://localhost:8080/health/ready" -TimeoutSec 5
        $httpOk = $http.StatusCode -eq 200
    } catch { $httpOk = $false }
    Write-Host ("HTTP 8080  {0}" -f $(if ($httpOk) { "reachable" } else { "unreachable" }))
    if (-not $httpOk) { $failed = $true }

    $client = [System.Net.Sockets.TcpClient]::new()
    try {
        $task = $client.ConnectAsync("127.0.0.1", 8554)
        $tcpOk = $task.Wait(3000) -and $client.Connected
    } catch { $tcpOk = $false } finally { $client.Dispose() }
    Write-Host ("RTSP 8554  {0}" -f $(if ($tcpOk) { "reachable" } else { "unreachable" }))
    if (-not $tcpOk) { $failed = $true }
} finally {
    Pop-Location
}
if ($failed) { exit 1 }
