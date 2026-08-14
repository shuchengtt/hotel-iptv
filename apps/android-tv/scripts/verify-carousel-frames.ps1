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
    @{
        Name = "酒店介绍"; Kind = "dark"
        Icon = @{ X = 145; Y = 750; Width = 60; Height = 65; Minimum = 300 }
        Label = @{ X = 207; Y = 750; Width = 143; Height = 65; Minimum = 650 }
    },
    @{
        Name = "电视直播"; Kind = "white"
        Icon = @{ X = 515; Y = 750; Width = 60; Height = 65; Minimum = 450 }
        Label = @{ X = 577; Y = 750; Width = 143; Height = 65; Minimum = 900 }
    },
    @{
        Name = "电影播放"; Kind = "white"
        Icon = @{ X = 884; Y = 750; Width = 60; Height = 65; Minimum = 375 }
        Label = @{ X = 946; Y = 750; Width = 143; Height = 65; Minimum = 875 }
    },
    @{
        Name = "公告信息"; Kind = "white"
        Icon = @{ X = 1253; Y = 750; Width = 60; Height = 65; Minimum = 240 }
        Label = @{ X = 1315; Y = 750; Width = 143; Height = 65; Minimum = 675 }
    }
)

function Get-ForegroundPixelCount {
    param(
        [System.Drawing.Bitmap] $Bitmap,
        [hashtable] $Region,
        [string] $Kind
    )

    $count = 0
    for ($y = $Region.Y; $y -lt ($Region.Y + $Region.Height); $y++) {
        for ($x = $Region.X; $x -lt ($Region.X + $Region.Width); $x++) {
            $pixel = $Bitmap.GetPixel($x, $y)
            if ($Kind -eq "dark") {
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

function Get-BackgroundBlendStats {
    param(
        [System.Drawing.Bitmap] $BeforeBitmap,
        [System.Drawing.Bitmap] $DuringBitmap,
        [System.Drawing.Bitmap] $AfterBitmap
    )

    [double] $beforeDuringAbsolute = 0
    [double] $duringAfterAbsolute = 0
    [double] $beforeAfterAbsolute = 0
    [double] $blendDotProduct = 0
    [double] $endpointSquared = 0
    [double] $duringSquared = 0
    [long] $channelCount = 0

    for ($y = 120; $y -lt 680; $y += 4) {
        for ($x = 50; $x -lt 900; $x += 4) {
            $beforePixel = $BeforeBitmap.GetPixel($x, $y)
            $duringPixel = $DuringBitmap.GetPixel($x, $y)
            $afterPixel = $AfterBitmap.GetPixel($x, $y)
            foreach ($channel in @("R", "G", "B")) {
                [double] $beforeValue = $beforePixel.$channel
                [double] $duringValue = $duringPixel.$channel
                [double] $afterValue = $afterPixel.$channel
                [double] $endpointDelta = $afterValue - $beforeValue
                [double] $duringDelta = $duringValue - $beforeValue

                $beforeDuringAbsolute += [Math]::Abs($duringDelta)
                $duringAfterAbsolute += [Math]::Abs($afterValue - $duringValue)
                $beforeAfterAbsolute += [Math]::Abs($endpointDelta)
                $blendDotProduct += $duringDelta * $endpointDelta
                $endpointSquared += $endpointDelta * $endpointDelta
                $duringSquared += $duringDelta * $duringDelta
                $channelCount++
            }
        }
    }

    if ($endpointSquared -eq 0) {
        throw "Carousel evidence is invalid: before and after backgrounds are decoded-identical."
    }

    [double] $alpha = $blendDotProduct / $endpointSquared
    [double] $residualSquared = [Math]::Max(
        0,
        $duringSquared - (2 * $alpha * $blendDotProduct) + ($alpha * $alpha * $endpointSquared)
    )

    return @{
        BeforeDuringMad = $beforeDuringAbsolute / $channelCount
        DuringAfterMad = $duringAfterAbsolute / $channelCount
        BeforeAfterMad = $beforeAfterAbsolute / $channelCount
        Alpha = $alpha
        NormalizedResidual = [Math]::Sqrt($residualSquared / $endpointSquared)
    }
}

$frames = @(
    @{ Name = "before"; Path = (Resolve-Path -LiteralPath $Before).Path },
    @{ Name = "during"; Path = (Resolve-Path -LiteralPath $During).Path },
    @{ Name = "after"; Path = (Resolve-Path -LiteralPath $After).Path }
)

$loadedFrames = @()
try {
    foreach ($frame in $frames) {
        $bitmap = [System.Drawing.Bitmap]::new($frame.Path)
        $loadedFrames += @{ Name = $frame.Name; Bitmap = $bitmap }
        if ($bitmap.Width -ne 1600 -or $bitmap.Height -ne 900) {
            throw "$($frame.Name) frame is $($bitmap.Width)x$($bitmap.Height); expected 1600x900."
        }

        foreach ($tile in $tileRegions) {
            foreach ($partName in @("Icon", "Label")) {
                $region = $tile[$partName]
                $count = Get-ForegroundPixelCount -Bitmap $bitmap -Region $region -Kind $tile.Kind
                $displayPart = if ($partName -eq "Icon") { "icon" } else { "label" }
                Write-Output "$($frame.Name) $($tile.Name) $displayPart`: $count foreground pixels"
                if ($count -lt $region.Minimum) {
                    throw "$($frame.Name) frame lost $($tile.Name) $displayPart`: $count < $($region.Minimum) pixels."
                }
            }
        }
    }

    $blend = Get-BackgroundBlendStats `
        -BeforeBitmap $loadedFrames[0].Bitmap `
        -DuringBitmap $loadedFrames[1].Bitmap `
        -AfterBitmap $loadedFrames[2].Bitmap

    Write-Output ("background decoded MAD: before/during={0:N3}, during/after={1:N3}, before/after={2:N3}" -f
        $blend.BeforeDuringMad, $blend.DuringAfterMad, $blend.BeforeAfterMad)
    Write-Output ("background blend: alpha={0:N3}, normalized residual={1:N3}" -f
        $blend.Alpha, $blend.NormalizedResidual)

    if ($blend.BeforeAfterMad -lt 10) {
        throw "Carousel evidence is invalid: before and after backgrounds do not differ materially."
    }
    if ($blend.BeforeDuringMad -lt 2 -or $blend.DuringAfterMad -lt 2) {
        throw "Carousel evidence is invalid: during background is decoded-identical or immaterially different from an endpoint."
    }
    if ($blend.Alpha -le 0.03 -or $blend.Alpha -ge 0.97) {
        throw "Carousel evidence is invalid: during background is not an intermediate blend (alpha=$($blend.Alpha))."
    }
    if ($blend.NormalizedResidual -gt 0.15) {
        throw "Carousel evidence is invalid: during background does not fit the endpoint blend (residual=$($blend.NormalizedResidual))."
    }
} finally {
    foreach ($frame in $loadedFrames) {
        $frame.Bitmap.Dispose()
    }
}

Write-Output "Carousel frame integrity passed."
