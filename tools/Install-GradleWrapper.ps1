param(
    [string] $GradleVersion = "9.7.0"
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

$temporaryRoot = Resolve-InWorkspace "_"
$temporaryDirectory = Join-Path $temporaryRoot ("gradle-wrapper-" + [System.Guid]::NewGuid().ToString("N"))
$wrapperDir = Resolve-InWorkspace "gradle\wrapper"
$distributionZip = Join-Path $temporaryDirectory "gradle-$GradleVersion-bin.zip"
$checksumFile = Join-Path $temporaryDirectory "gradle-$GradleVersion-bin.zip.sha256"
$wrapperJar = Resolve-InWorkspace "gradle\wrapper\gradle-wrapper.jar"
$stagedWrapperJar = Join-Path $temporaryDirectory "gradle-wrapper.jar"
$wrapperBackup = Join-Path $temporaryDirectory "previous-gradle-wrapper.jar"

New-Item -ItemType Directory -Force -Path $temporaryDirectory, $wrapperDir | Out-Null

try {

$distributionUrl = "https://services.gradle.org/distributions/gradle-$GradleVersion-bin.zip"
$checksumUrl = "$distributionUrl.sha256"

Write-Host "Downloading Gradle $GradleVersion distribution..."
Invoke-WebRequest -Uri $distributionUrl -OutFile $distributionZip
Invoke-WebRequest -Uri $checksumUrl -OutFile $checksumFile

$expectedHash = ((Get-Content -LiteralPath $checksumFile -Raw).Trim() -split "\s+")[0].ToUpperInvariant()
$actualHash = (Get-FileHash -LiteralPath $distributionZip -Algorithm SHA256).Hash.ToUpperInvariant()

if ($actualHash -ne $expectedHash) {
    throw "Gradle distribution SHA-256 mismatch. Expected $expectedHash but found $actualHash."
}

Add-Type -AssemblyName System.IO.Compression.FileSystem

$archive = [System.IO.Compression.ZipFile]::OpenRead($distributionZip)

function Copy-ZipEntryToFile {
    param(
        [System.IO.Compression.ZipArchiveEntry] $Entry,
        [string] $Destination
    )

    $inputStream = $Entry.Open()
    try {
        $outputStream = [System.IO.File]::Create($Destination)
        try {
            $inputStream.CopyTo($outputStream)
        } finally {
            $outputStream.Dispose()
        }
    } finally {
        $inputStream.Dispose()
    }
}

function Assert-WrapperJar {
    param([string] $Path)

    $wrapperArchive = [System.IO.Compression.ZipFile]::OpenRead($Path)
    try {
        $mainClass = $wrapperArchive.Entries | Where-Object {
            $_.FullName -eq "org/gradle/wrapper/GradleWrapperMain.class"
        } | Select-Object -First 1
        if ($null -eq $mainClass) {
            throw "Gradle wrapper payload is missing GradleWrapperMain.class."
        }
    } finally {
        $wrapperArchive.Dispose()
    }
}

try {
    $legacyEntryName = "gradle-$GradleVersion/lib/plugins/gradle-wrapper-$GradleVersion.jar"
    $legacyEntry = $archive.Entries | Where-Object { $_.FullName -eq $legacyEntryName } | Select-Object -First 1

    if ($null -ne $legacyEntry) {
        Copy-ZipEntryToFile -Entry $legacyEntry -Destination $stagedWrapperJar
    } else {
        $mainEntryName = "gradle-$GradleVersion/lib/plugins/gradle-wrapper-main-$GradleVersion.jar"
        $mainEntry = $archive.Entries | Where-Object { $_.FullName -eq $mainEntryName } | Select-Object -First 1

        if ($null -eq $mainEntry) {
            throw "Gradle wrapper jar was not found in the Gradle distribution. Checked $legacyEntryName and $mainEntryName."
        }

        $mainJar = Join-Path $temporaryDirectory "gradle-wrapper-main-$GradleVersion.jar"
        Copy-ZipEntryToFile -Entry $mainEntry -Destination $mainJar

        $mainArchive = [System.IO.Compression.ZipFile]::OpenRead($mainJar)
        try {
            $embeddedEntry = $mainArchive.Entries | Where-Object { $_.FullName -eq "gradle-wrapper.jar" } | Select-Object -First 1
            if ($null -eq $embeddedEntry) {
                throw "Embedded gradle-wrapper.jar was not found in $mainEntryName"
            }

            Copy-ZipEntryToFile -Entry $embeddedEntry -Destination $stagedWrapperJar
        } finally {
            $mainArchive.Dispose()
        }
    }
} finally {
    $archive.Dispose()
}

Assert-WrapperJar -Path $stagedWrapperJar
$replacedExistingWrapper = Test-Path -LiteralPath $wrapperJar -PathType Leaf
if ($replacedExistingWrapper) {
    [System.IO.File]::Replace($stagedWrapperJar, $wrapperJar, $wrapperBackup)
} else {
    [System.IO.File]::Move($stagedWrapperJar, $wrapperJar)
}
try {
    Assert-WrapperJar -Path $wrapperJar
} catch {
    if ($replacedExistingWrapper -and (Test-Path -LiteralPath $wrapperBackup -PathType Leaf)) {
        [System.IO.File]::Replace($wrapperBackup, $wrapperJar, $null)
    } elseif (Test-Path -LiteralPath $wrapperJar) {
        Remove-Item -LiteralPath $wrapperJar -Force
    }
    throw
}

Write-Host "Installed Gradle wrapper jar at $wrapperJar"
Write-Host "You can now run: .\gradlew.bat check"
} finally {
    if (Test-Path -LiteralPath $temporaryDirectory) {
        Remove-Item -LiteralPath $temporaryDirectory -Recurse -Force
    }
    if ((Test-Path -LiteralPath $temporaryRoot -PathType Container) -and
        $null -eq (Get-ChildItem -LiteralPath $temporaryRoot -Force | Select-Object -First 1)) {
        Remove-Item -LiteralPath $temporaryRoot -Force
    }
}
