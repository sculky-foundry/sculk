package io.sculk.installer;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.artifact.ArtifactRetentionPolicy;
import io.sculk.patcher.artifact.WorkspaceArtifactManager;
import io.sculk.patcher.artifact.WorkspaceCommandContext;
import io.sculk.patcher.artifact.WorkspaceCommandRunner;
import io.sculk.patcher.artifact.WorkspaceHygienePolicy;
import io.sculk.patcher.io.JDKHTTPResourceClient;
import io.sculk.patcher.io.OfficialJarDownloader;
import io.sculk.patcher.io.SHA1Verifier;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import io.sculk.patcher.server.ServerManagedFilePolicy;
import io.sculk.patcher.validation.CanonicalSourceIdentityService;
import io.sculk.patcher.validation.RuntimeBuildEvidenceLoader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Developer diagnostic only. This never writes or upgrades release smoke evidence. */
public final class ServerSmokeMain {
    private static final long MAX_LOG_BYTES = 8L * 1024L * 1024L;

    private ServerSmokeMain() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 3 || !args[1].matches("[0-9]+\\.[0-9]+(?:\\.[0-9]+)?")
            || !Set.of("true", "false").contains(args[2])) {
            throw new IllegalArgumentException("Expected workspace, exact version and explicit EULA acceptance boolean");
        }
        Path workspace = Path.of(args[0]).toAbsolutePath().normalize();
        String version = args[1];
        WorkspacePathValidator validator = new WorkspacePathValidator();
        Path runtime = validator.revalidateForMutation(workspace,
            workspace.resolve(".generated/runtime/" + version + "/server/sculk-" + version + "-server.jar"));
        Path buildReport = runtime.resolveSibling("sculk-" + version + "-server.build-report.txt");
        var identity = new RuntimeBuildEvidenceLoader().load(buildReport).identity();
        var supported = new io.sculk.patcher.manifest.SupportedVersionsLoader()
            .load(workspace.resolve("manifests/supported-versions.json"))
            .requireSupported(version, io.sculk.patcher.RuntimeTarget.SERVER, true);
        if (!version.equals(identity.minecraftVersion()) || identity.target() != io.sculk.patcher.RuntimeTarget.SERVER
            || !supported.sourceVersionFor(version).equals(identity.officialSourceVersion())
            || !new SHA256Hasher().sha256(runtime).equals(identity.runtimeSHA256())) {
            throw new PatcherException("Diagnostic runtime SHA-256 does not match its build report");
        }
        Path reportRoot = validator.revalidateForMutation(workspace, workspace.resolve("build/reports/sculk/smoke/" + version));
        Files.createDirectories(reportRoot);
        Path report = reportRoot.resolve("server-smoke.json");
        Optional<Path> javaHome = Java25RuntimeLocator.system().resolve(Optional.empty());
        Map<String, JSONValue> values = new LinkedHashMap<>();
        values.put("minecraftVersion", string(version));
        values.put("officialSourceVersion", string(identity.officialSourceVersion()));
        values.put("runtimeSha256", string(identity.runtimeSHA256()));
        values.put("buildSourceSha256", string(identity.source().canonicalSourceSHA256()));
        values.put("currentSourceSha256", string(new CanonicalSourceIdentityService().identify(workspace).canonicalSourceSHA256()));
        values.put("releaseEvidence", new JSONValue.JSONBoolean(false));
        values.put("platform", string(System.getProperty("os.name") + "/" + System.getProperty("os.arch")));
        String status = "pending";
        String reason = javaHome.isEmpty() ? "BLOCKED: no complete Java 25 runtime was found"
            : "BLOCKED: explicit disposable-test EULA acceptance was not supplied";
        if (javaHome.isPresent()) {
            Path java = javaHome.orElseThrow().resolve("bin").resolve(
                System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("windows") ? "java.exe" : "java");
            Path javaLog = validator.revalidateForMutation(workspace, reportRoot.resolve("java-identity.log"));
            Process inspection = new ProcessBuilder(java.toString(), "-XshowSettings:properties", "-version")
                .redirectErrorStream(true).redirectOutput(javaLog.toFile()).start();
            try {
                if (!inspection.waitFor(10, TimeUnit.SECONDS) || inspection.exitValue() != 0) {
                    throw new PatcherException("Selected executable identity inspection failed");
                }
                List<String> identityLines = readLog(javaLog).lines().map(String::strip)
                    .filter(line -> line.matches("(java\\.(vendor|version|runtime\\.version)|os\\.(name|arch)) = .+")).toList();
                Files.writeString(javaLog, String.join("\n", identityLines) + "\n");
                for (String line : identityLines) {
                    String[] field = line.split(" = ", 2);
                    values.put(field[0], string(field[1]));
                }
                if (!readLog(javaLog).matches("(?s).*java\\.version = 25(?:[. +\\r\\n]).*")) {
                    throw new PatcherException("Selected executable did not report Java 25");
                }
            } finally { terminate(inspection); }
            SHA1Verifier sha1 = new SHA1Verifier();
            WorkspaceCommandRunner runner = new WorkspaceCommandRunner(new WorkspaceArtifactManager(workspace, validator),
                new WorkspaceHygienePolicy(workspace, validator),
                new OfficialJarDownloader(new JDKHTTPResourceClient(), sha1, validator), sha1);
            try {
                boolean fullRun = runner.run(new WorkspaceCommandContext(workspace, "diagnostic-server-smoke", Set.of(reportRoot)),
                    ArtifactRetentionPolicy.KEEP_EXPLICIT_DEBUG_EVIDENCE, session -> {
                        Path worldRoot = session.sessionRoot().resolve("disposable-server");
                        boolean accepted = Boolean.parseBoolean(args[2]);
                        prepareDisposableServer(worldRoot, accepted);
                        List<String> command = List.of(java.toString(), "-Xms256M", "-Xmx1G", "-jar", runtime.toString(), "nogui");
                        if (!accepted) {
                            Path log = validator.revalidateForMutation(workspace, reportRoot.resolve("licence-preflight.log"));
                            Process process = new ProcessBuilder(command).directory(worldRoot.toFile())
                                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
                            try {
                                if (!process.waitFor(45, TimeUnit.SECONDS) || process.exitValue() == 0
                                    || !readLog(log).contains("Sculk server EULA.md is set to EULA=FALSE.")) {
                                    throw new PatcherException("SERVER did not reach its EULA preflight; inspect " + log);
                                }
                                if (Files.exists(worldRoot.resolve("smoke-world/level.dat"))) {
                                    throw new PatcherException("SERVER created a world without EULA acceptance");
                                }
                            } finally { terminate(process); }
                            return false;
                        }
                        runRound(command, worldRoot, validator.revalidateForMutation(workspace,
                            reportRoot.resolve("first-start.log")), Duration.ofMinutes(3));
                        if (!Files.isRegularFile(worldRoot.resolve("smoke-world/level.dat"))) {
                            throw new PatcherException("SERVER stopped without saving its disposable world");
                        }
                        runRound(command, worldRoot, validator.revalidateForMutation(workspace,
                            reportRoot.resolve("reopen.log")), Duration.ofMinutes(3));
                        return true;
                    }).value();
                status = fullRun ? "pass" : "pending";
                reason = fullRun
                    ? "Diagnostic SERVER start/save/reopen/clean process exit passed; release/manual/client/LAN/GPU evidence remains unchanged"
                    : "BLOCKED: real SERVER reached EULA preflight; no EULA acceptance supplied, no world created";
            } catch (RuntimeException failure) {
                status = "failed";
                reason = failure.getMessage();
            }
        }
        values.put("status", string(status));
        values.put("reason", string(reason));
        validator.revalidateForMutation(workspace, report);
        Files.writeString(report, JSONWriter.write(new JSONValue.JSONObject(values)));
        System.out.println(status + ": " + reason + "; report=" + report);
        if (!status.equals("pass")) throw new PatcherException(reason);
    }

    static void prepareDisposableServer(Path worldRoot, boolean accepted) throws IOException {
        Files.createDirectory(worldRoot);
        // The Sculk bundler checks its own file before handing off to Minecraft.
        Files.writeString(worldRoot.resolve(ServerManagedFilePolicy.EULA_FILE),
            accepted ? "EULA=TRUE\n" : "EULA=FALSE\n");
        Files.writeString(worldRoot.resolve("eula.txt"), "eula=" + accepted + "\n");
        Files.writeString(worldRoot.resolve(ServerManagedFilePolicy.SERVER_PROPERTIES),
            "server-ip=127.0.0.1\nserver-port=0\nonline-mode=false\nview-distance=2\nsimulation-distance=2\nmax-players=1\nlevel-name=smoke-world\n");
    }

    static void runRound(List<String> command, Path worldRoot, Path log, Duration deadline) throws Exception {
        Process process = new ProcessBuilder(command).directory(worldRoot.toFile())
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        long expires = System.nanoTime() + deadline.toNanos();
        try {
            while (!readLog(log).contains("Done (")) {
                if (!process.isAlive()) throw new PatcherException("SERVER exited before startup; inspect " + log);
                if (System.nanoTime() >= expires) throw new PatcherException("SERVER startup timed out");
                Thread.sleep(100);
            }
            process.getOutputStream().write("save-all flush\nstop\n".getBytes(StandardCharsets.UTF_8));
            process.getOutputStream().flush();
            if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new PatcherException("SERVER did not stop cleanly");
            }
            if (!readLog(log).contains("Stopping server")) throw new PatcherException("SERVER shutdown log is missing");
        } finally { terminate(process); }
    }

    private static String readLog(Path log) throws IOException {
        if (!Files.exists(log)) return "";
        if (Files.size(log) > MAX_LOG_BYTES) throw new PatcherException("SERVER diagnostic log exceeded its size limit");
        return Files.readString(log);
    }

    private static void terminate(Process process) throws InterruptedException {
        if (!process.isAlive()) return;
        List<ProcessHandle> children = process.descendants().toList();
        process.destroy();
        if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly();
        for (ProcessHandle child : children) if (child.isAlive()) child.destroyForcibly();
        if (!process.waitFor(10, TimeUnit.SECONDS)) throw new PatcherException("SERVER process could not be reaped");
    }

    private static JSONValue.JSONString string(String value) { return new JSONValue.JSONString(value); }
}
