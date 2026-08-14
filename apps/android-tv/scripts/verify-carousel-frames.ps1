param(
    [Parameter(Mandatory = $true)]
    [string] $Before,
    [Parameter(Mandatory = $true)]
    [string] $During,
    [Parameter(Mandatory = $true)]
    [string] $After
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Drawing

$tileRegions = @(
    @{ Name = "酒店介绍"; X = 72; Y = 714; Width = 349; Height = 138; Kind = "dark" },
    @{ Name = "电视直播"; X = 442; Y = 714; Width = 347; Height = 138; Kind = "white" },
    @{ Name = "电影播放"; X = 811; Y = 714; Width = 348; Height = 138; Kind = "white" },
    @{ Name = "公告信息"; X = 1180; Y = 714; Width = 348; Height = 138; Kind = "white" }
)

function Get-ForegroundPixelCount {
    param(
        [System.Drawing.Bitmap] $Bitmap,
        [hashtable] $Region
    )

    $count = 0
    for ($y = $Region.Y; $y -lt ($Region.Y + $Region.Height); $y++) {
        for ($x = $Region.X; $x -lt ($Region.X + $Region.Width); $x++) {
            $pixel = $Bitmap.GetPixel($x, $y)
            if ($Region.Kind -eq "dark") {
                if (
                    $pixel.R -ge 20 -and $pixel.R -le 75 -and
                    $pixel.G -ge 15 -and $pixel.G -le 65 -and
                    $pixel.B -le 40
                ) {
                    $count++
                }
            } elseif ($pixel.R -ge 225 -and $pixel.G -ge 225 -and $pixel.B -ge 225) {
                $count++
            }
        }
    }
    return $count
}

$frames = @(
    @{ Name = "before"; Path = (Resolve-Path -LiteralPath $Before).Path },
    @{ Name = "during"; Path = (Resolve-Path -LiteralPath $During).Path },
    @{ Name = "after"; Path = (Resolve-Path -LiteralPath $After).Path }
)

$hashes = $frames | ForEach-Object {
    (Get-FileHash -LiteralPath $_.Path -Algorithm SHA256).Hash
}
if (@($hashes | Select-Object -Unique).Count -ne 3) {
    throw "Carousel evidence is invalid: before, during, and after frames must be three distinct images."
}

foreach ($frame in $frames) {
    $bitmap = [System.Drawing.Bitmap]::new($frame.Path)
    try {
        if ($bitmap.Width -ne 1600 -or $bitmap.Height -ne 900) {
            throw "$($frame.Name) frame is $($bitmap.Width)x$($bitmap.Height); expected 1600x900."
        }

        foreach ($region in $tileRegions) {
            $count = Get-ForegroundPixelCount -Bitmap $bitmap -Region $region
            $minimum = if ($region.Kind -eq "dark") { 700 } else { 800 }
            Write-Output "$($frame.Name) $($region.Name): $count foreground pixels"
            if ($count -lt $minimum) {
                throw "$($frame.Name) frame lost $($region.Name) foreground: $count < $minimum pixels."
            }
        }
    } finally {
        $bitmap.Dispose()
    }
}

Write-Output "Carousel frame integrity passed."
