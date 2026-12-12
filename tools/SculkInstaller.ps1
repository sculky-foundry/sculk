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
$repairScript = Join-Path $scriptDir "Repair-SculkClient.ps1"

if (-not (Test-Path -LiteralPath $repairScript)) {
    throw "Missing Sculk installer backend: $repairScript"
}

& $repairScript @PSBoundParameters
