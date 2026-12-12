package io.sculk.patcher.server;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.SculkBuildVersion;
import io.sculk.patcher.assets.BrandAssets;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

public final class ServerDistributionBuilder {
    private final WorkspacePathValidator workspacePathValidator;
    private final SHA256Hasher sha256Hasher;
    private final ServerManagedFilePolicy managedFilePolicy;
    private final Clock clock;

    public ServerDistributionBuilder(
        final WorkspacePathValidator workspacePathValidator,
        final SHA256Hasher sha256Hasher,
        final Clock clock
    ) {
        this.workspacePathValidator = workspacePathValidator;
        this.sha256Hasher = sha256Hasher;
        this.managedFilePolicy = new ServerManagedFilePolicy();
        this.clock = clock;
    }

    public Distribution build(
        final ServerInstallRequest request,
        final Path stagingDirectory,
        final String transactionID
    ) {
        return this.build(request, stagingDirectory, transactionID, OptionalInt.empty(), Optional.empty());
    }

    Distribution build(
        final ServerInstallRequest request,
        final Path stagingDirectory,
        final String transactionID,
        final OptionalInt legacyMemoryGb,
        final Optional<String> existingLegacyLauncherSHA256
    ) {
        Path staging = stagingDirectory.toAbsolutePath().normalize();
        if (Files.exists(staging)) {
            throw new PatcherException("Sculk server staging directory already exists: " + staging);
        }
        try {
            Files.createDirectories(staging);
            String runtimeName = ServerManagedFilePolicy.runtimeJarName(request.minecraftVersion());
            Path runtime = staging.resolve(runtimeName);
            Files.copy(request.sourceRuntimeJar(), runtime);
            String runtimeSHA256 = this.sha256Hasher.sha256(runtime);
            if (!request.runtimeSHA256().equals(runtimeSHA256)) {
                throw new PatcherException(
                    "Sculk server runtime SHA-256 changed before distribution staging"
                );
            }

            Path report = staging.resolve(ServerManagedFilePolicy.buildReportName(request.minecraftVersion()));
            Files.copy(request.sourceBuildReport(), report);

            var sourceIcon = new BrandAssets(this.workspacePathValidator)
                .minecraftServerIcon(request.workspace(), request.officialSourceVersion())
                .orElseThrow(() -> new PatcherException("Sculk server icon asset is missing"));
            Files.write(staging.resolve(ServerManagedFilePolicy.SERVER_ICON), sourceIcon.bytes());

            Files.writeString(
                staging.resolve(ServerManagedFilePolicy.EULA_FILE),
                request.acceptMinecraftEula() ? "EULA=TRUE\n" : "EULA=FALSE\n",
                StandardCharsets.UTF_8
            );
            Files.writeString(
                staging.resolve(ServerManagedFilePolicy.SERVER_PROPERTIES),
                "motd=\nsimulation-distance=12\nwhite-list=false\n",
                StandardCharsets.UTF_8
            );

            Path launcher = staging.resolve(request.platform().scriptName());
            Files.writeString(
                launcher,
                launcherScript(request, runtimeName),
                StandardCharsets.UTF_8
            );
            if (request.platform() == ServerLauncherPlatform.UNIX) {
                makeExecutable(launcher);
            }

            List<String> managedFiles = new ArrayList<>(
                this.managedFilePolicy.managedFiles(request.minecraftVersion(), request.platform())
            );
            if (legacyMemoryGb.isPresent() || existingLegacyLauncherSHA256.isPresent()) {
                String name = ServerManagedFilePolicy.legacyLauncherName(request.minecraftVersion());
                Path alias = staging.resolve(name);
                if (legacyMemoryGb.isPresent()) {
                    Files.writeString(alias, """
                        $ErrorActionPreference = 'Stop'
                        & (Join-Path $PSScriptRoot 'run-sculk.ps1') '-Xmx%dM'
                        exit $LASTEXITCODE
                        """.formatted(1024L * legacyMemoryGb.getAsInt()), StandardCharsets.UTF_8);
                } else {
                    Path previous = request.serverDirectory().resolve(name);
                    Files.copy(previous, alias, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                    if (!Files.isRegularFile(alias, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                        || !existingLegacyLauncherSHA256.orElseThrow().equals(this.sha256Hasher.sha256(alias))) {
                        throw new PatcherException("Sculk legacy launcher changed before distribution staging");
                    }
                }
                managedFiles.add(name);
            }

            List<String> checksumLines = new ArrayList<>();
            for (String relative : managedFiles.stream().filter(path -> !ServerManagedFilePolicy.CHECKSUMS.equals(path))
                .sorted().toList()) {
                checksumLines.add(this.sha256Hasher.sha256(staging.resolve(relative)) + "  " + relative);
            }
            Path checksums = staging.resolve(ServerManagedFilePolicy.CHECKSUMS);
            Files.writeString(
                checksums,
                String.join("\n", checksumLines) + "\n",
                StandardCharsets.UTF_8
            );

            Map<String, String> managedHashes = new LinkedHashMap<>();
            for (String relative : managedFiles.stream().sorted().toList()) {
                managedHashes.put(relative, this.sha256Hasher.sha256(staging.resolve(relative)));
            }
            ServerInstallManifest manifest = new ServerInstallManifest(
                1,
                SculkBuildVersion.current(),
                request.minecraftVersion(),
                "server",
                Instant.now(this.clock),
                runtimeSHA256,
                transactionID,
                request.platform(),
                request.javaHome(),
                managedHashes
            );
            Path installManifest = staging.resolve(ServerManagedFilePolicy.INSTALL_MANIFEST);
            manifest.write(installManifest);
            return new Distribution(staging, manifest, runtime, report, installManifest);
        } catch (IOException exception) {
            throw new PatcherException("Failed to stage Sculk server distribution", exception);
        }
    }

    private static String launcherScript(
        final ServerInstallRequest request,
        final String runtimeName
    ) {
        return request.platform() == ServerLauncherPlatform.WINDOWS
            ? windowsLauncher(request.javaHome(), runtimeName)
            : unixLauncher(request.javaHome(), runtimeName);
    }

    private static String windowsLauncher(
        final Optional<Path> javaHome,
        final String runtimeName
    ) {
        String preferred = javaHome.map(path -> path.resolve("bin").resolve("java.exe").toString())
            .orElse("")
            .replace("'", "''");
        return """
            param(
                [Parameter(ValueFromRemainingArguments = $true)]
                [string[]] $JavaArgs
            )

            $ErrorActionPreference = 'Stop'
            $serverDirectory = Split-Path -Parent $MyInvocation.MyCommand.Path
            $preferredJava = '%s'
            $candidates = [System.Collections.Generic.List[string]]::new()
            if ($preferredJava) { $candidates.Add($preferredJava) }
            if ($env:JAVA_HOME) { $candidates.Add((Join-Path $env:JAVA_HOME 'bin\\java.exe')) }
            $pathJava = Get-Command java -ErrorAction SilentlyContinue
            if ($pathJava) { $candidates.Add($pathJava.Source) }

            $selectedJava = $null
            foreach ($candidate in $candidates) {
                if (-not (Test-Path -LiteralPath $candidate -PathType Leaf)) { continue }
                $versionText = & {
                    # Windows PowerShell reports redirected native stderr as an error record.
                    $ErrorActionPreference = 'Continue'
                    $probeOutput = & $candidate -version 2>&1
                    if ($LASTEXITCODE -eq 0) {
                        $probeOutput | Select-Object -First 1
                    }
                }
                if ($versionText -match 'version\\s+"(?<major>\\d+)') {
                    if ([int]$Matches.major -eq 25) {
                        $selectedJava = $candidate
                        break
                    }
                }
            }
            if (-not $selectedJava) {
                throw 'Sculk server requires Java 25. Use --java-home, JAVA_HOME, or PATH.'
            }

            Push-Location -LiteralPath $serverDirectory
            try {
                & $selectedJava @JavaArgs -jar (Join-Path $serverDirectory '%s') nogui
                $serverExitCode = $LASTEXITCODE
            } finally {
                Pop-Location
            }
            exit $serverExitCode
            """.formatted(preferred, runtimeName.replace("'", "''"));
    }

    private static String unixLauncher(
        final Optional<Path> javaHome,
        final String runtimeName
    ) {
        String preferred = javaHome.map(path -> path.resolve("bin").resolve("java").toString())
            .orElse("");
        return """
            #!/usr/bin/env sh
            set -eu

            server_directory=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
            preferred_java=%s
            selected_java=

            for candidate in "$preferred_java" "${JAVA_HOME:+$JAVA_HOME/bin/java}" "$(command -v java 2>/dev/null || true)"; do
                [ -n "$candidate" ] || continue
                [ -x "$candidate" ] || continue
                version_text=$("$candidate" -version 2>&1 | sed -n '1p')
                major=$(printf '%%s\n' "$version_text" | sed -n 's/.*version "\\([0-9][0-9]*\\).*/\\1/p')
                if [ "$major" = "25" ]; then
                    selected_java=$candidate
                    break
                fi
            done

            if [ -z "$selected_java" ]; then
                printf '%%s\n' 'Sculk server requires Java 25. Use --java-home, JAVA_HOME, or PATH.' >&2
                exit 3
            fi

            cd "$server_directory"
            exec "$selected_java" "$@" -jar "$server_directory/%s" nogui
            """.formatted(shellQuote(preferred), runtimeName);
    }

    private static String shellQuote(final String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }

    private static void makeExecutable(final Path script) throws IOException {
        try {
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(script);
            permissions = new java.util.HashSet<>(permissions);
            permissions.add(PosixFilePermission.OWNER_EXECUTE);
            permissions.add(PosixFilePermission.GROUP_EXECUTE);
            permissions.add(PosixFilePermission.OTHERS_EXECUTE);
            Files.setPosixFilePermissions(script, permissions);
        } catch (UnsupportedOperationException ignored) {
            // The Windows filesystem does not expose POSIX executable bits.
        }
    }

    public record Distribution(
        Path root,
        ServerInstallManifest manifest,
        Path runtimeJar,
        Path buildReport,
        Path installManifest
    ) {
    }
}
