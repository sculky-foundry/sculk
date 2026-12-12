param(
    [switch] $Apply
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

$scriptDir = Split-Path -Parent $PSCommandPath
$workspace = [System.IO.Path]::GetFullPath((Join-Path $scriptDir ".."))
$gradle = Join-Path $workspace "gradlew.bat"
$mode = if ($Apply) { "apply" } else { "dry-run" }

function Remove-SculkGeneratedDirectory {
    param([Parameter(Mandatory = $true)][string] $RelativePath)

    $target = [System.IO.Path]::GetFullPath((Join-Path $workspace $RelativePath))
    $workspacePrefix = $workspace.TrimEnd([System.IO.Path]::DirectorySeparatorChar) +
        [System.IO.Path]::DirectorySeparatorChar
    if (-not $target.StartsWith($workspacePrefix, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "Refusing unsafe generated-directory cleanup target: $target"
    }
    if (-not (Test-Path -LiteralPath $target)) {
        return
    }

    $targetRoot = Get-Item -LiteralPath $target -Force
    if (-not $targetRoot.PSIsContainer -or
        ($targetRoot.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
        throw "Refusing to remove an unsafe generated-directory target: $target"
    }
    $linkedEntry = Get-ChildItem -LiteralPath $target -Recurse -Force |
        Where-Object { ($_.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0 } |
        Select-Object -First 1
    if ($null -ne $linkedEntry) {
        throw "Refusing to traverse a linked generated-directory entry: $($linkedEntry.FullName)"
    }

    Remove-Item -LiteralPath $target -Recurse -Force
    if (Test-Path -LiteralPath $target) {
        throw "Generated-directory cleanup did not complete: $target"
    }
}

& $gradle --no-daemon --no-parallel --max-workers=1 --console=plain --dependency-verification=strict workspaceHygiene "-PsculkHygieneMode=$mode"
if ($LASTEXITCODE -ne 0) {
    throw "Sculk workspace hygiene failed with exit code $LASTEXITCODE."
}
if ($Apply) {
    & $gradle --no-daemon --no-parallel --max-workers=1 --console=plain --dependency-verification=strict verifyNoMinecraftArtifacts
    if ($LASTEXITCODE -ne 0) {
        throw "Sculk artifact verification failed with exit code $LASTEXITCODE."
    }

    foreach ($relativePath in @("build", "installer/build", "patcher/build", ".gradle")) {
        Remove-SculkGeneratedDirectory -RelativePath $relativePath
    }
}
