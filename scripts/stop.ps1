$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    docker compose stop
    if ($LASTEXITCODE -ne 0) { throw "服务停止失败。" }
    Write-Host "IPTV 服务已停止，数据卷已保留。"
} finally {
    Pop-Location
}
