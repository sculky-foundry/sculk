param(
    [string[]] $Version = @(),
    [switch] $AllSupported,
    [string] $OutputRoot = [Environment]::GetFolderPath("Desktop"),
    [int] $MaximumMemoryGb = 0,
    [switch] $AcceptEula,
    [switch] $Build
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

$scriptDir = Split-Path -Parent $PSCommandPath
$workspace = [System.IO.Path]::GetFullPath((Join-Path $scriptDir ".."))

function Resolve-InWorkspace {
    param([string] $Path)

    $resolved = [System.IO.Path]::GetFullPath((Join-Path $workspace $Path))
    $workspacePrefix = $workspace.TrimEnd([System.IO.Path]::DirectorySeparatorChar, [System.IO.Path]::AltDirectorySeparatorChar)

    if ($resolved -ne $workspacePrefix -and -not $resolved.StartsWith($workspacePrefix + [System.IO.Path]::DirectorySeparatorChar, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "Refusing to access path outside workspace: $resolved"
    }

    return $resolved
}

function Resolve-InOutputRoot {
    param([string] $Path)

    $root = [System.IO.Path]::GetFullPath($OutputRoot)
    $resolved = [System.IO.Path]::GetFullPath((Join-Path $root $Path))
    $rootPrefix = $root.TrimEnd([System.IO.Path]::DirectorySeparatorChar, [System.IO.Path]::AltDirectorySeparatorChar)

    if ($resolved -ne $rootPrefix -and -not $resolved.StartsWith($rootPrefix + [System.IO.Path]::DirectorySeparatorChar, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "Refusing to write outside output root: $resolved"
    }

    return $resolved
}

function Measure-MaximumMemoryGb {
    $os = Get-CimInstance Win32_OperatingSystem
    $totalMb = [int][Math]::Floor($os.TotalVisibleMemorySize / 1024)
    $freeMb = [int][Math]::Floor($os.FreePhysicalMemory / 1024)
    $reserveMb = 2048
    $capMb = 8192
    $byTotal = [int][Math]::Floor($totalMb * 0.50)
    $byFree = [int][Math]::Floor(($freeMb - $reserveMb) * 0.75)
    $candidateMb = [Math]::Min($byTotal, $byFree)
    $candidateMb = [Math]::Max(1024, $candidateMb)
    $candidateMb = [Math]::Min($capMb, $candidateMb)
    $roundedMb = [Math]::Max(1024, [Math]::Floor($candidateMb / 1024) * 1024)

    [pscustomobject]@{
        MaximumMemoryGb = [int]($roundedMb / 1024)
        TotalMemoryMb = $totalMb
        FreeMemoryMb = $freeMb
        ReserveMemoryMb = $reserveMb
        CandidateMemoryMb = $candidateMb
        MaximumMemoryMb = $roundedMb
    }
}

if ($MaximumMemoryGb -lt 0) {
    throw "MaximumMemoryGb cannot be negative."
}

$memoryMeasurement = if ($MaximumMemoryGb -eq 0) {
    Measure-MaximumMemoryGb
} else {
    [pscustomobject]@{
        MaximumMemoryGb = $MaximumMemoryGb
        TotalMemoryMb = $null
        FreeMemoryMb = $null
        ReserveMemoryMb = $null
        CandidateMemoryMb = $MaximumMemoryGb * 1024
        MaximumMemoryMb = $MaximumMemoryGb * 1024
    }
}

if ($memoryMeasurement.MaximumMemoryGb -lt 1) {
    throw "MaximumMemoryGb must be at least 1."
}

$supportedManifest = Get-Content -Raw -LiteralPath (Resolve-InWorkspace "manifests\supported-versions.json") | ConvertFrom-Json
$supportedVersions = @($supportedManifest.versions | Where-Object { $_.targets -contains "server" })

if ($AllSupported) {
    $selectedVersions = @($supportedVersions | Select-Object -ExpandProperty id)
} elseif ($Version.Count -gt 0) {
    $selectedVersions = $Version
} else {
    $selectedVersions = @($supportedVersions | Where-Object { $_.installerStatus -eq "recommended" } | Select-Object -First 1 -ExpandProperty id)
}

if ($selectedVersions.Count -eq 0) {
    throw "No supported server versions selected."
}

$versionById = @{}
foreach ($entry in $supportedVersions) {
    $versionById[$entry.id] = $entry
}
foreach ($id in $selectedVersions) {
    if (-not $versionById.ContainsKey($id)) {
        throw "Unsupported server version: $id"
    }
}

$wrapperJar = Resolve-InWorkspace "gradle\wrapper\gradle-wrapper.jar"
if (-not (Test-Path -LiteralPath $wrapperJar -PathType Leaf)) {
    & powershell -NoProfile -ExecutionPolicy Bypass -File (Resolve-InWorkspace "tools\Install-GradleWrapper.ps1")
}

foreach ($id in $selectedVersions) {
    $versionEntry = $versionById[$id]
    $id = $versionEntry.id
    $baseName = "sculk-$id-server"
    $targetDir = Resolve-InOutputRoot $baseName

    $previousExportDirectory = [Environment]::GetEnvironmentVariable("SCULK_LEGACY_EXPORT_DIRECTORY", "Process")
    Push-Location -LiteralPath $workspace
    try {
        if ($Build) {
            $experimentalArg = if ($versionEntry.releaseOnly) { "" } else { " --experimental" }
            & .\gradlew.bat --console=plain --dependency-verification=strict :installer:run "--args=--build-local-runtime --version $id --target server$experimentalArg" | Out-Host
            if ($LASTEXITCODE -ne 0) {
                throw "Sculk server build failed for $id with exit code $LASTEXITCODE."
            }
        }
        $eulaChoice = if ($AcceptEula) { "true" } else { "false" }
        [Environment]::SetEnvironmentVariable("SCULK_LEGACY_EXPORT_DIRECTORY", $targetDir, "Process")
        $hash = & .\gradlew.bat --console=plain --dependency-verification=strict --quiet exportRetainedServer `
            "-PsculkExportVersion=$id" "-PsculkExportMemoryGb=$($memoryMeasurement.MaximumMemoryGb)" `
            "-PsculkExportAcceptEula=$eulaChoice"
        if ($LASTEXITCODE -ne 0) {
            throw "Server export failed for $id. If the runtime is missing, use -Build. For an unmanaged destination, choose a new -OutputRoot."
        }
    } finally {
        [Environment]::SetEnvironmentVariable("SCULK_LEGACY_EXPORT_DIRECTORY", $previousExportDirectory, "Process")
        Pop-Location
    }
    if ($hash -isnot [string] -or $hash -cnotmatch '^[a-f0-9]{64}$') {
        throw "Server export returned an invalid SHA-256 for $id."
    }
    [pscustomobject]@{
        Version = $id
        Folder = $targetDir
        Jar = "$baseName.jar"
        Launcher = "$baseName.ps1"
        MaximumMemoryGb = $memoryMeasurement.MaximumMemoryGb
        MeasuredTotalMemoryMb = $memoryMeasurement.TotalMemoryMb
        MeasuredFreeMemoryMb = $memoryMeasurement.FreeMemoryMb
        Sha256 = $hash
    }
}
