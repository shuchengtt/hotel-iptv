param(
    [string]$BaseUrl = "http://127.0.0.1:8080",
    [string]$ProjectName = "iptv-implementation"
)

$ErrorActionPreference = "Stop"
$receiptText = docker compose -p $ProjectName exec -T api python -c "from pathlib import Path; print(Path('/data/vod/demo-seed-receipt.json').read_text(encoding='utf-8'))"
if ($LASTEXITCODE -ne 0) { throw "无法读取点播种子回执" }
$receipt = $receiptText | ConvertFrom-Json
$results = @($receipt.results)
if ($results.Count -ne 5) { throw "期望 5 个点播资源，实际为 $($results.Count)" }

foreach ($item in $results) {
    if (-not $item.storage_key) { throw "$($item.title) 缺少本地存储键" }
    $url = "$($BaseUrl.TrimEnd('/'))/vod-media/$($item.storage_key)"
    $response = Invoke-WebRequest -Uri $url -Headers @{ Range = "bytes=0-1023" } -UseBasicParsing
    if ([int]$response.StatusCode -ne 206) { throw "$($item.title) 未返回 206 Partial Content" }
    if (-not $response.Headers["Content-Range"]) { throw "$($item.title) 缺少 Content-Range" }
    if ($response.RawContentLength -le 0 -or $response.RawContentLength -gt 1024) {
        throw "$($item.title) Range 返回字节数异常: $($response.RawContentLength)"
    }
    Write-Host "[OK] $($item.category) / $($item.title) - $($response.RawContentLength) bytes"
}

Write-Host "5 个本地点播资源的 HTTP Range 验证通过。"
