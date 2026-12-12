package io.sculk.patcher.inspect;

import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.artifact.ArtifactRetentionPolicy;
import io.sculk.patcher.artifact.WorkspaceArtifactManager;
import io.sculk.patcher.artifact.WorkspaceCommandContext;
import io.sculk.patcher.artifact.WorkspaceCommandRunner;
import io.sculk.patcher.artifact.WorkspaceHygienePolicy;
import io.sculk.patcher.install.InstallMode;
import io.sculk.patcher.install.InstallPlanner;
import io.sculk.patcher.install.InstallRequest;
import io.sculk.patcher.io.JDKHTTPResourceClient;
import io.sculk.patcher.io.OfficialJarDownloader;
import io.sculk.patcher.io.SHA1Verifier;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.manifest.SupportedVersionsLoader;
import io.sculk.patcher.mojang.MojangManifestClient;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Set;
import java.util.zip.ZipFile;

/** Read-only shader inspection through the same ephemeral leases as runtime assembly. */
public final class ShaderResourceInspectionMain {
    private static final String ROOT = "assets/minecraft/shaders/";
    private static final int MAX_TEXT_BYTES = 1024 * 1024;

    private ShaderResourceInspectionMain() {
    }

    public static void main(final String[] args) {
        if (args.length != 3) {
            throw new IllegalArgumentException("Expected workspace, exact version, and shader entry or directory.");
        }
        validateEntry(args[2]);
        Path workspace = Path.of(args[0]).toAbsolutePath().normalize();
        var paths = new WorkspacePathValidator();
        var versions = new SupportedVersionsLoader().load(workspace.resolve("manifests/supported-versions.json"));
        var http = new JDKHTTPResourceClient();
        var sha1 = new SHA1Verifier();
        var plan = new InstallPlanner(versions, new MojangManifestClient(http), paths).plan(
            new InstallRequest(args[1], Set.of(RuntimeTarget.CLIENT), false, workspace, InstallMode.INSPECT_TARGETS)
        );
        var runner = new WorkspaceCommandRunner(new WorkspaceArtifactManager(workspace, paths),
            new WorkspaceHygienePolicy(workspace, paths), new OfficialJarDownloader(http, sha1, paths), sha1);
        var result = runner.run(new WorkspaceCommandContext(workspace, "inspect-shader-resource"),
            ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT, session -> {
                var step = plan.steps().getFirst();
                Path jar = session.acquire(plan.officialSourceVersion(), step.mojangSide(), step.download());
                return inspect(jar, args[2]);
            });
        System.out.println(result.value());
        System.out.println(result.cleanupReport());
    }

    static String inspect(final Path jar, final String entry) throws IOException {
        validateEntry(entry);
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            if (entry.endsWith("/")) {
                return zip.stream().filter(candidate -> !candidate.isDirectory() && candidate.getName().startsWith(entry))
                    .map(java.util.zip.ZipEntry::getName).sorted().collect(java.util.stream.Collectors.joining("\n"));
            }
            var resource = zip.getEntry(entry);
            if (resource == null || resource.isDirectory()) {
                throw new IllegalArgumentException("Exact shader resource is missing: " + entry);
            }
            try (var input = zip.getInputStream(resource)) {
                byte[] bytes = input.readNBytes(MAX_TEXT_BYTES + 1);
                if (bytes.length > MAX_TEXT_BYTES) {
                    throw new IllegalArgumentException("Shader resource exceeds the inspection limit: " + entry);
                }
                return entry + "\nsha256=" + java.util.HexFormat.of().formatHex(sha256(bytes))
                    + "\n" + new String(bytes, StandardCharsets.UTF_8);
            }
        }
    }

    private static void validateEntry(final String entry) {
        if (!entry.startsWith(ROOT) || entry.contains("..") || entry.contains("\\")
            || entry.contains(":") || !(entry.endsWith("/") || entry.endsWith(".glsl")
                || entry.endsWith(".fsh") || entry.endsWith(".vsh"))) {
            throw new IllegalArgumentException("Select one Minecraft shader resource or shader directory.");
        }
    }

    private static byte[] sha256(final byte[] bytes) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime.", exception);
        }
    }
}
