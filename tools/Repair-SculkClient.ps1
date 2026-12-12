param(
    [string[]] $Version = @("26.2"),
    [switch] $AllSupportedVersions,
    [ValidateSet("Install", "Repair", "Reinstall")]
    [string] $Mode = "Repair",
    [string] $MinecraftDir = (Join-Path $env:APPDATA ".minecraft")
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

$scriptDir = Split-Path -Parent $PSCommandPath
$workspace = [System.IO.Path]::GetFullPath((Join-Path $scriptDir ".."))
$gradle = Join-Path $workspace "gradlew.bat"
$manifestPath = Join-Path $workspace "manifests\supported-versions.json"

function Quote-GradleApplicationArg {
    param([string] $Value)

    if ($Value -match '[\s"]') {
        return '"' + ($Value -replace '"', '\"') + '"'
    }
    return $Value
}

$supportedVersions = (Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json).versions
if ($AllSupportedVersions) {
    $Version = @($supportedVersions | Where-Object {
        $_.releaseOnly -and $_.targets -contains "client"
    } | ForEach-Object { $_.id })
}
if ($Version.Count -eq 0) {
    throw "At least one Sculk client version is required."
}

foreach ($minecraftVersion in $Version) {
    $entry = $supportedVersions | Where-Object { $_.id -eq $minecraftVersion } | Select-Object -First 1
    if ($null -eq $entry -or $entry.targets -notcontains "client") {
        throw "Unsupported Sculk client version: $minecraftVersion"
    }

    $installerArgs = @(
        "--install-client",
        "--version", $minecraftVersion,
        "--minecraft-dir", $MinecraftDir
    )
    if (-not $entry.releaseOnly) {
        $installerArgs += "--experimental"
    }
    if ($Mode -eq "Repair") {
        $installerArgs += "--repair"
    } elseif ($Mode -eq "Reinstall") {
        $installerArgs += "--reinstall"
    }

    $quotedArgs = ($installerArgs | ForEach-Object { Quote-GradleApplicationArg $_ }) -join " "
    & $gradle --console=plain :installer:run "--args=$quotedArgs"
    if ($LASTEXITCODE -ne 0) {
        throw "Sculk client $Mode failed for $minecraftVersion with exit code $LASTEXITCODE."
    }
}

Write-Host "Sculk client $Mode complete for: $($Version -join ', ')"
