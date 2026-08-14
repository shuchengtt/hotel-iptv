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

$checker = Join-Path $PSScriptRoot "verify-carousel-frames.ps1"
$tempDirectory = Join-Path ([System.IO.Path]::GetTempPath()) "iptv-carousel-checker-$([guid]::NewGuid())"
New-Item -ItemType Directory -Path $tempDirectory | Out-Null

function Invoke-Checker {
    param(
        [string] $BeforePath,
        [string] $DuringPath,
        [string] $AfterPath
    )

    $output = & pwsh -NoProfile -File $checker `
        -Before $BeforePath -During $DuringPath -After $AfterPath 2>&1 | Out-String
    return @{ ExitCode = $LASTEXITCODE; Output = $output }
}

function Save-ErasedRegion {
    param(
        [string] $Source,
        [string] $Destination,
        [System.Drawing.Rectangle] $Region,
        [System.Drawing.Color] $Fill
    )

    $bitmap = [System.Drawing.Bitmap]::new($Source)
    try {
        $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
        try {
            $brush = [System.Drawing.SolidBrush]::new($Fill)
            try {
                $graphics.FillRectangle($brush, $Region)
            } finally {
                $brush.Dispose()
            }
        } finally {
            $graphics.Dispose()
        }
        $bitmap.Save($Destination, [System.Drawing.Imaging.ImageFormat]::Png)
    } finally {
        $bitmap.Dispose()
    }
}

$failures = [System.Collections.Generic.List[string]]::new()
try {
    $goodResult = Invoke-Checker $Before $During $After
    if ($goodResult.ExitCode -ne 0) {
        $failures.Add("known-good direct frames were rejected")
    } else {
        Write-Output "PASS known-good direct frames accepted"
    }

    $iconErased = Join-Path $tempDirectory "during-live-icon-erased.png"
    Save-ErasedRegion -Source $During -Destination $iconErased `
        -Region ([System.Drawing.Rectangle]::new(515, 750, 60, 65)) `
        -Fill ([System.Drawing.Color]::FromArgb(255, 24, 28, 32))
    $iconResult = Invoke-Checker $Before $iconErased $After
    if ($iconResult.ExitCode -eq 0 -or $iconResult.Output -notmatch "lost 电视直播 icon") {
        $failures.Add("erased live icon was accepted")
    } else {
        Write-Output "PASS erased live icon rejected by icon-region assertion"
    }

    $labelErased = Join-Path $tempDirectory "during-hotel-label-erased.png"
    Save-ErasedRegion -Source $During -Destination $labelErased `
        -Region ([System.Drawing.Rectangle]::new(207, 750, 143, 65)) `
        -Fill ([System.Drawing.Color]::FromArgb(255, 255, 176, 0))
    $labelResult = Invoke-Checker $Before $labelErased $After
    if ($labelResult.ExitCode -eq 0 -or $labelResult.Output -notmatch "lost 酒店介绍 label") {
        $failures.Add("erased hotel label was accepted")
    } else {
        Write-Output "PASS erased hotel label rejected by label-region assertion"
    }

    $metadataOnlyDuplicate = Join-Path $tempDirectory "during-metadata-only.png"
    Copy-Item -LiteralPath $Before -Destination $metadataOnlyDuplicate
    [System.IO.File]::AppendAllText($metadataOnlyDuplicate, "irrelevant metadata")
    $duplicateResult = Invoke-Checker $Before $metadataOnlyDuplicate $After
    if (
        $duplicateResult.ExitCode -eq 0 -or
        $duplicateResult.Output -notmatch "during background is decoded-identical"
    ) {
        $failures.Add("decoded-identical metadata variant was accepted as during")
    } else {
        Write-Output "PASS decoded-identical metadata variant rejected by pixel comparison"
    }

    $nonBlend = Join-Path $tempDirectory "during-non-blend.png"
    Save-ErasedRegion -Source $During -Destination $nonBlend `
        -Region ([System.Drawing.Rectangle]::new(50, 120, 850, 560)) `
        -Fill ([System.Drawing.Color]::FromArgb(255, 190, 20, 170))
    $nonBlendResult = Invoke-Checker $Before $nonBlend $After
    if (
        $nonBlendResult.ExitCode -eq 0 -or
        $nonBlendResult.Output -notmatch "not an intermediate blend|does not fit the endpoint blend"
    ) {
        $failures.Add("materially distinct non-blend during frame was accepted")
    } else {
        Write-Output "PASS materially distinct non-blend frame rejected by blend-fit assertion"
    }
} finally {
    Remove-Item -LiteralPath $tempDirectory -Recurse -Force
}

if ($failures.Count -gt 0) {
    throw "Carousel checker self-test failed: $($failures -join '; ')."
}

Write-Output "Carousel checker self-test passed: good frames accepted; erased icon, erased label, decoded-identical metadata variant, and non-blend frame rejected."
