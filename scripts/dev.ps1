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
    $watcherScript = Join-Path $PSScriptRoot "recording-watch.ps1"
    $runtimeDirectory = Join-Path $root ".runtime"
    $watcherMetadataPath = Join-Path $runtimeDirectory "recording-watch.pid.json"
    [System.IO.Directory]::CreateDirectory($runtimeDirectory) | Out-Null
    . $watcherScript
    $existing = $null
    if (Test-Path -LiteralPath $watcherMetadataPath -PathType Leaf) {
        try { $existing = Get-Content -LiteralPath $watcherMetadataPath -Raw | ConvertFrom-Json } catch { $existing = $null }
    }
    $watcherRunning = $null -ne $existing -and (Test-WorkspaceOwnedRecordingWatchProcess -ProcessId ([int]$existing.ProcessId) -WorkspaceRoot $root -ScriptPath $watcherScript)
    if (-not $watcherRunning) {
        $runningWatcher = Get-CimInstance Win32_Process -Filter "Name = 'powershell.exe'" | Where-Object {
            Test-WorkspaceOwnedRecordingWatchProcess -ProcessId $_.ProcessId -WorkspaceRoot $root -ScriptPath $watcherScript
        } | Select-Object -First 1
        if ($null -ne $runningWatcher) {
            $existing = [pscustomobject]@{ ProcessId = $runningWatcher.ProcessId }
            $watcherRunning = $true
        }
    }
    if (-not $watcherRunning) {
        if (Test-Path -LiteralPath $watcherMetadataPath -PathType Leaf) { Remove-Item -LiteralPath $watcherMetadataPath -Force }
        $arguments = '-NoProfile -ExecutionPolicy Bypass -File "{0}" -WorkspaceRoot "{1}"' -f $watcherScript, $root
        $watcher = Start-Process -FilePath "powershell.exe" -ArgumentList $arguments -WindowStyle Hidden -PassThru
        [pscustomobject]@{
            ProcessId = $watcher.Id
            WorkspaceRoot = $root
            ScriptPath = $watcherScript
            StartedAt = [DateTime]::UtcNow.ToString("o")
        } | ConvertTo-Json | Set-Content -LiteralPath $watcherMetadataPath -Encoding UTF8
        Write-Host "录像磁盘监控已启动。"
    } else {
        if (-not (Test-Path -LiteralPath $watcherMetadataPath -PathType Leaf)) {
            [pscustomobject]@{
                ProcessId = $existing.ProcessId
                WorkspaceRoot = $root
                ScriptPath = $watcherScript
                StartedAt = $null
            } | ConvertTo-Json | Set-Content -LiteralPath $watcherMetadataPath -Encoding UTF8
        }
        Write-Host "录像磁盘监控已在运行。"
    }
    Write-Host "IPTV 服务已启动：http://localhost:8080"
} finally {
    Pop-Location
}
