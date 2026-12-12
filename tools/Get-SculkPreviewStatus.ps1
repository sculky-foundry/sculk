#requires -Version 5.1

<#
.SYNOPSIS
Shows the latest Minecraft Java Edition versions and the Sculk Preview base.
.EXAMPLE
.\tools\Get-SculkPreviewStatus.ps1
#>

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

$cataloguePath = Join-Path (Split-Path -Parent $PSScriptRoot) "manifests/supported-versions.json"
$manifestUri = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"

try {
    $catalogue = Get-Content -LiteralPath $cataloguePath -Raw -Encoding UTF8 | ConvertFrom-Json
    $preview = @($catalogue.versions | Where-Object { $_.releaseOnly -is [bool] -and -not $_.releaseOnly })
    if ($preview.Count -gt 1) {
        throw "Expected at most one Preview entry, found $($preview.Count)."
    }
    $previewSource = $null
    if ($preview.Count -eq 1) {
        $previewId = $preview[0].id
        $previewSource = $preview[0].officialSourceVersion
        if ($previewId -isnot [string] -or [string]::IsNullOrWhiteSpace($previewId) -or
            $previewSource -isnot [string] -or [string]::IsNullOrWhiteSpace($previewSource)) {
            throw "The Preview entry must specify an ID and an exact Minecraft source version."
        }
    }
} catch {
    throw "Could not read the Sculk Preview base from $cataloguePath. $($_.Exception.Message)"
}

try {
    $manifest = Invoke-RestMethod -Uri $manifestUri -UseBasicParsing -TimeoutSec 15 -MaximumRedirection 0
    $latestRelease = $manifest.latest.release
    $latestSnapshot = $manifest.latest.snapshot
    if ($latestRelease -isnot [string] -or [string]::IsNullOrWhiteSpace($latestRelease) -or
        $latestSnapshot -isnot [string] -or [string]::IsNullOrWhiteSpace($latestSnapshot)) {
        throw "The manifest must specify the latest release and snapshot IDs."
    }
} catch {
    throw "Could not read the Minecraft Java Edition version manifest. $($_.Exception.Message)"
}

"Minecraft latest release: $latestRelease"
"Minecraft latest snapshot: $($latestSnapshot.ToUpperInvariant())"
if ($null -eq $previewSource) {
    "Sculk Preview: Not configured"
    return
}
"Sculk Preview: $($previewSource.ToUpperInvariant())"
""

if ($latestSnapshot -ceq $previewSource) {
    "Sculk Preview is up to date."
} else {
    "Sculk Preview could be updated to the latest snapshot."
}
