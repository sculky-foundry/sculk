param(
    [string[]] $Version = @("26.2"),
    [switch] $AllSupportedVersions,
    [ValidateSet("Install", "Repair", "Reinstall")]
    [string] $Mode = "Repair",
    [string] $MinecraftDir = (Join-Path $env:APPDATA ".minecraft"),
    [string] $Repository = "sculk-dot-io/sculk",
    [string] $Release = "latest",
    [string] $AssetPattern = "sculk-installer*.zip",
    [string] $WorkRoot = (Join-Path (Join-Path $env:TEMP "_") ("sculk-bootstrap-" + [System.Guid]::NewGuid().ToString("N"))),
    [switch] $KeepWorkRoot,
    [switch] $SkipChecksum
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

function Invoke-GitHubJson {
    param([string] $Uri)

    Invoke-RestMethod -Uri $Uri -Headers @{
        "Accept" = "application/vnd.github+json"
        "User-Agent" = "SculkBootstrap"
    }
}

function Get-SculkRelease {
    if ($Release -eq "latest") {
        return Invoke-GitHubJson "https://api.github.com/repos/$Repository/releases/latest"
    }

    return Invoke-GitHubJson "https://api.github.com/repos/$Repository/releases/tags/$Release"
}

function Select-SculkAsset {
    param($ReleaseMetadata)

    $matches = @($ReleaseMetadata.assets | Where-Object {
        $_.name -like $AssetPattern -and $_.name -notlike "*.sha256" -and $_.name -notlike "*.sha256.txt"
    })

    if ($matches.Count -ne 1) {
        throw "Expected exactly one Sculk installer release asset matching '$AssetPattern' but found $($matches.Count)."
    }

    return $matches[0]
}

function Get-ExpectedSha256 {
    param(
        $ReleaseMetadata,
        $Asset
    )

    if ($Asset.PSObject.Properties.Name -contains "digest" -and $Asset.digest -like "sha256:*") {
        return $Asset.digest.Substring("sha256:".Length).Trim().ToLowerInvariant()
    }

    $checksumAsset = @($ReleaseMetadata.assets | Where-Object {
        $_.name -eq ($Asset.name + ".sha256") -or $_.name -eq ($Asset.name + ".sha256.txt") -or $_.name -eq "SHA256SUMS"
    }) | Select-Object -First 1

    if ($null -eq $checksumAsset) {
        if ($SkipChecksum) {
            Write-Warning "No SHA-256 checksum asset was found for $($Asset.name); continuing because -SkipChecksum was specified."
            return $null
        }

        throw "Missing SHA-256 checksum for Sculk release asset $($Asset.name)."
    }

    $checksumFile = Join-Path $WorkRoot $checksumAsset.name
    Invoke-WebRequest -Uri $checksumAsset.browser_download_url -OutFile $checksumFile -Headers @{
        "User-Agent" = "SculkBootstrap"
    }
    $content = Get-Content -Raw -LiteralPath $checksumFile

    foreach ($line in ($content -split "`r?`n")) {
        $trimmed = $line.Trim()
        if ($trimmed -match "^(?<hash>[A-Fa-f0-9]{64})(\s+\*?\s*(?<name>.+))?$") {
            $name = $Matches["name"]
            if ([string]::IsNullOrWhiteSpace($name) -or $name.Trim() -eq $Asset.name) {
                return $Matches["hash"].ToLowerInvariant()
            }
        }
    }

    throw "Checksum asset did not contain a SHA-256 entry for $($Asset.name)."
}

function Assert-Sha256 {
    param(
        [string] $Path,
        [string] $Expected
    )

    if ([string]::IsNullOrWhiteSpace($Expected)) {
        return
    }

    $actual = (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
    if ($actual -ne $Expected) {
        throw "Sculk release asset SHA-256 mismatch. Expected $Expected but found $actual."
    }
}

function Find-SculkPayloadWorkspace {
    param([string] $Root)

    $candidates = New-Object System.Collections.Generic.List[string]
    $candidates.Add($Root)
    Get-ChildItem -LiteralPath $Root -Recurse -Directory | ForEach-Object {
        $candidates.Add($_.FullName)
    }

    foreach ($candidate in $candidates) {
        $supportedVersions = Join-Path $candidate "manifests\supported-versions.json"
        $patches = Join-Path $candidate "patches"
        $overlays = Join-Path $candidate "overlays"
        if ((Test-Path -LiteralPath $supportedVersions) -and (Test-Path -LiteralPath $patches) -and (Test-Path -LiteralPath $overlays)) {
            return $candidate
        }
    }

    throw "The Sculk installer payload is missing manifests, patches, or Sculk-owned overlay source."
}

function Find-SculkInstallerScript {
    param([string] $Root)

    $script = Get-ChildItem -LiteralPath $Root -Recurse -File -Filter "sculk-installer.bat" |
        Select-Object -First 1

    if ($null -eq $script) {
        throw "The Sculk installer payload does not contain bin\sculk-installer.bat."
    }

    return $script.FullName
}

function Invoke-SculkInstaller {
    param(
        [string] $InstallerScript,
        [string[]] $Arguments
    )

    & $InstallerScript @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "Sculk installer command failed with exit code $LASTEXITCODE."
    }
}

if ($AllSupportedVersions) {
    $Version = @("26.1", "26.1.1", "26.1.2", "26.2")
}

if ($Version.Count -eq 0) {
    throw "At least one Sculk-supported Minecraft version is required."
}

$createdWorkRoot = $false
$usesDefaultTemporaryParent = -not $PSBoundParameters.ContainsKey("WorkRoot")

try {
    New-Item -ItemType Directory -Force -Path $WorkRoot | Out-Null
    $createdWorkRoot = $true

    $releaseMetadata = Get-SculkRelease
    $asset = Select-SculkAsset $releaseMetadata
    $assetPath = Join-Path $WorkRoot $asset.name
    $expectedSha256 = Get-ExpectedSha256 $releaseMetadata $asset

    Write-Host "Downloading Sculk installer asset $($asset.name) from $Repository release $($releaseMetadata.tag_name)..."
    Invoke-WebRequest -Uri $asset.browser_download_url -OutFile $assetPath -Headers @{
        "User-Agent" = "SculkBootstrap"
    }
    Assert-Sha256 $assetPath $expectedSha256

    $payloadRoot = Join-Path $WorkRoot "payload"
    Expand-Archive -LiteralPath $assetPath -DestinationPath $payloadRoot -Force

    $payloadWorkspace = Find-SculkPayloadWorkspace $payloadRoot
    $installerScript = Find-SculkInstallerScript $payloadRoot

    foreach ($minecraftVersion in $Version) {
        $installArgs = @(
            "--install-client",
            "--version", $minecraftVersion,
            "--minecraft-dir", $MinecraftDir,
            "--workspace", $payloadWorkspace
        )
        if ($Mode -eq "Repair") {
            $installArgs += "--repair"
        } elseif ($Mode -eq "Reinstall") {
            $installArgs += "--reinstall"
        }

        Invoke-SculkInstaller $installerScript $installArgs
    }

    Write-Host "Sculk $Mode complete for: $($Version -join ', ')"
} finally {
    if ($createdWorkRoot -and -not $KeepWorkRoot -and (Test-Path -LiteralPath $WorkRoot)) {
        Remove-Item -LiteralPath $WorkRoot -Recurse -Force
        Write-Host "Removed Sculk bootstrap work folder: $WorkRoot"
        $temporaryParent = Split-Path -Parent $WorkRoot
        if ($usesDefaultTemporaryParent -and
            (Split-Path -Leaf $temporaryParent) -eq "_" -and
            (Test-Path -LiteralPath $temporaryParent -PathType Container) -and
            $null -eq (Get-ChildItem -LiteralPath $temporaryParent -Force | Select-Object -First 1)) {
            Remove-Item -LiteralPath $temporaryParent -Force
        }
    } elseif ($KeepWorkRoot) {
        Write-Host "Keeping Sculk bootstrap work folder because -KeepWorkRoot was specified: $WorkRoot"
    }
}
