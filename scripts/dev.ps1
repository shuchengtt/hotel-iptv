$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    docker info *> $null
    if ($LASTEXITCODE -ne 0) { throw "Docker Desktop 未启动或不可用。" }

    if (-not (Test-Path ".env")) {
        Copy-Item ".env.example" ".env"
        Write-Host "已从 .env.example 创建 .env。"
    }

    docker compose up -d --build postgres mediamtx
    if ($LASTEXITCODE -ne 0) { throw "基础服务启动失败。" }
    $adminExists = docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -tAc "SELECT EXISTS (SELECT 1 FROM admins);"' 2>$null
    $needsBootstrap = ($LASTEXITCODE -ne 0) -or ($adminExists.Trim() -ne "t")
    $bootstrapPassword = $env:ADMIN_BOOTSTRAP_PASSWORD
    $placeholders = @("replace-before-first-migration", "change-me", "changeme", "password")
    if ($needsBootstrap -and ([string]::IsNullOrWhiteSpace($bootstrapPassword) -or $placeholders -contains $bootstrapPassword.ToLowerInvariant())) {
        if (-not [Environment]::UserInteractive) { throw "首次启动需要 ADMIN_BOOTSTRAP_PASSWORD，非交互环境请通过当前进程环境变量提供。" }
        $secure = Read-Host "请输入首次管理员密码" -AsSecureString
        $credential = [pscredential]::new("bootstrap", $secure)
        $bootstrapPassword = $credential.GetNetworkCredential().Password
        if ([string]::IsNullOrWhiteSpace($bootstrapPassword)) { throw "首次管理员密码不能为空。" }
    }
    try {
        if ($needsBootstrap) { $env:ADMIN_BOOTSTRAP_PASSWORD = $bootstrapPassword }
        docker compose --profile tools run --rm --build migrate alembic upgrade head
        if ($LASTEXITCODE -ne 0) { throw "数据库迁移失败。" }
    } finally {
        Remove-Item Env:ADMIN_BOOTSTRAP_PASSWORD -ErrorAction SilentlyContinue
        $bootstrapPassword = $null
        $credential = $null
        $secure = $null
    }
    docker compose up -d --build api nginx
    if ($LASTEXITCODE -ne 0) { throw "应用服务启动失败。" }
    $watcherLauncher = Join-Path $PSScriptRoot "start-recording-watch.ps1"
    & $watcherLauncher -WorkspaceRoot $root
    Write-Host "IPTV 服务已启动：http://localhost:8080"
} finally {
    Pop-Location
}
