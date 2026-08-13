$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    docker info *> $null
    if ($LASTEXITCODE -ne 0) { throw "Docker Desktop 未启动或不可用。" }

    if (-not (Test-Path ".env")) {
        Copy-Item ".env.example" ".env"
        Write-Host "已从 .env.example 创建 .env，请确认首次管理员密码。"
    }

    docker compose up -d --build postgres mediamtx
    if ($LASTEXITCODE -ne 0) { throw "基础服务启动失败。" }
    docker compose --profile tools run --rm --build migrate alembic upgrade head
    if ($LASTEXITCODE -ne 0) { throw "数据库迁移失败。" }
    docker compose up -d --build api nginx
    if ($LASTEXITCODE -ne 0) { throw "应用服务启动失败。" }
    Write-Host "IPTV 服务已启动：http://localhost:8080"
} finally {
    Pop-Location
}
