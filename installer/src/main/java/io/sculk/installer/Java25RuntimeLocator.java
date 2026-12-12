package io.sculk.installer;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

final class Java25RuntimeLocator {
    private static final Pattern JAVA_VERSION = Pattern.compile(
        "(?m)^JAVA_VERSION=\"(?<major>\\d+)(?:[^\"]*)\"$"
    );
    private static final Path MICROSOFT_LAUNCHER_RUNTIME = Path.of(
        "Packages",
        "Microsoft.4297127D64EC6_8wekyb3d8bbwe",
        "LocalCache",
        "Local",
        "runtime"
    );

    private final Map<String, String> environment;
    private final String operatingSystem;
    private final Path userHome;

    Java25RuntimeLocator(
        final Map<String, String> environment,
        final String operatingSystem,
        final Path userHome
    ) {
        this.environment = Map.copyOf(environment);
        this.operatingSystem = operatingSystem.toLowerCase(Locale.ROOT);
        this.userHome = userHome.toAbsolutePath().normalize();
    }

    static Java25RuntimeLocator system() {
        return new Java25RuntimeLocator(
            System.getenv(),
            System.getProperty("os.name"),
            Path.of(System.getProperty("user.home"))
        );
    }

    Optional<Path> resolve(final Optional<Path> requestedHome) {
        if (requestedHome.isPresent()) {
            Path requested = requestedHome.orElseThrow().toAbsolutePath().normalize();
            if (!this.isJava25Home(requested)) {
                throw new IllegalArgumentException(
                    "--java-home does not identify a complete Java 25 runtime: " + requested
                );
            }
            return Optional.of(requested);
        }

        LinkedHashSet<Path> candidates = new LinkedHashSet<>();
        this.addLauncherRuntimes(candidates);
        this.addEnvironmentHome(candidates, "JAVA_HOME");
        this.addPathHomes(candidates);
        return candidates.stream().filter(this::isJava25Home).findFirst();
    }

    private void addLauncherRuntimes(final LinkedHashSet<Path> candidates) {
        String localApplicationData = this.environment.get("LOCALAPPDATA");
        if (localApplicationData != null && !localApplicationData.isBlank()) {
            this.addRuntimeRoot(
                candidates,
                Path.of(localApplicationData).resolve(MICROSOFT_LAUNCHER_RUNTIME)
            );
        }
        String applicationData = this.environment.get("APPDATA");
        if (applicationData != null && !applicationData.isBlank()) {
            this.addRuntimeRoot(candidates, Path.of(applicationData).resolve(".minecraft/runtime"));
        }
        this.addRuntimeRoot(candidates, this.userHome.resolve(".minecraft/runtime"));
        this.addRuntimeRoot(
            candidates,
            this.userHome.resolve("Library/Application Support/minecraft/runtime")
        );
    }

    private void addRuntimeRoot(
        final LinkedHashSet<Path> candidates,
        final Path runtimeRoot
    ) {
        for (Path component : directDirectories(runtimeRoot)) {
            for (Path platform : directDirectories(component)) {
                for (Path home : directDirectories(platform)) {
                    candidates.add(home.toAbsolutePath().normalize());
                }
            }
        }
    }

    private void addEnvironmentHome(
        final LinkedHashSet<Path> candidates,
        final String variable
    ) {
        String value = this.environment.get(variable);
        if (value != null && !value.isBlank()) {
            candidates.add(Path.of(value).toAbsolutePath().normalize());
        }
    }

    private void addPathHomes(final LinkedHashSet<Path> candidates) {
        String searchPath = this.environment.get("PATH");
        if (searchPath == null || searchPath.isBlank()) {
            return;
        }
        String executable = this.operatingSystem.contains("windows") ? "java.exe" : "java";
        for (String entry : searchPath.split(Pattern.quote(File.pathSeparator))) {
            String unquoted = entry.strip().replaceAll("^\"|\"$", "");
            if (unquoted.isEmpty()) {
                continue;
            }
            Path binary = Path.of(unquoted).resolve(executable).toAbsolutePath().normalize();
            Path bin = binary.getParent();
            if (bin != null && bin.getParent() != null) {
                candidates.add(bin.getParent());
            }
        }
    }

    private boolean isJava25Home(final Path home) {
        if (!Files.isDirectory(home, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(home)) {
            return false;
        }
        Path release = home.resolve("release");
        String executableName = this.operatingSystem.contains("windows") ? "java.exe" : "java";
        Path executable = home.resolve("bin").resolve(executableName);
        if (!Files.isRegularFile(release, LinkOption.NOFOLLOW_LINKS)
            || Files.isSymbolicLink(release)
            || !Files.isRegularFile(executable, LinkOption.NOFOLLOW_LINKS)
            || Files.isSymbolicLink(executable)) {
            return false;
        }
        try {
            Matcher version = JAVA_VERSION.matcher(Files.readString(release));
            return version.find() && "25".equals(version.group("major"));
        } catch (IOException exception) {
            return false;
        }
    }

    private static List<Path> directDirectories(final Path directory) {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
            || Files.isSymbolicLink(directory)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(directory)) {
            return entries
                .filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                .filter(path -> !Files.isSymbolicLink(path))
                .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                .toList();
        } catch (IOException exception) {
            return List.of();
        }
    }
}
