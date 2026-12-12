package io.sculk.installer;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.artifact.ArtifactRetentionPolicy;
import io.sculk.patcher.artifact.WorkspaceArtifactManager;
import io.sculk.patcher.artifact.WorkspaceArtifactPaths;
import io.sculk.patcher.artifact.WorkspaceCommandContext;
import io.sculk.patcher.artifact.WorkspaceCommandRunner;
import io.sculk.patcher.artifact.WorkspaceHygienePolicy;
import io.sculk.patcher.io.JDKHTTPResourceClient;
import io.sculk.patcher.io.OfficialJarDownloader;
import io.sculk.patcher.io.SHA1Verifier;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.manifest.SupportedVersionsLoader;
import io.sculk.patcher.server.ServerInstallRequest;
import io.sculk.patcher.server.ServerInstallResult;
import io.sculk.patcher.server.ServerInstallTransaction;
import io.sculk.patcher.server.ServerLauncherPlatform;
import io.sculk.patcher.server.ServerManagedFilePolicy;
import io.sculk.patcher.validation.RuntimeBuildEvidenceLoader;
import java.nio.file.Path;
import java.util.Optional;

public final class LegacyServerExportMain {
    private LegacyServerExportMain() {
    }

    public static void main(final String[] args) {
        if (args.length != 5 || !("true".equals(args[4]) || "false".equals(args[4]))) {
            throw new IllegalArgumentException("Expected workspace, version, destination, memory in GiB and EULA choice");
        }
        var result = export(Path.of(args[0]), args[1], Path.of(args[2]), Integer.parseInt(args[3]),
            Boolean.parseBoolean(args[4]));
        System.out.println(result.runtimeSHA256());
    }

    static ServerInstallResult export(
        final Path workspace,
        final String version,
        final Path directory,
        final int maximumMemoryGb,
        final boolean acceptEula
    ) {
        WorkspacePathValidator paths = new WorkspacePathValidator();
        var options = new InstallerServerOptions(directory, Optional.empty(), acceptEula);
        options.requireOutsideWorkspace(workspace);
        var versions = new SupportedVersionsLoader().load(
            paths.resolveInside(workspace, Path.of("manifests", "supported-versions.json")));
        var selected = versions.requireSupported(version, RuntimeTarget.SERVER, true);
        if (!selected.id().equals(version)) {
            throw new PatcherException("Server export requires an exact configured Minecraft version");
        }
        SHA1Verifier sha1 = new SHA1Verifier();
        var runner = new WorkspaceCommandRunner(
            new WorkspaceArtifactManager(workspace, paths),
            new WorkspaceHygienePolicy(workspace, paths),
            new OfficialJarDownloader(new JDKHTTPResourceClient(), sha1, paths),
            sha1
        );
        return runner.run(new WorkspaceCommandContext(workspace, "export-server"),
            ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT, session -> {
                Path root = WorkspaceArtifactPaths.runtimeOutputRoot().resolve(version).resolve("server");
                Path runtime = paths.revalidateForMutation(workspace,
                    root.resolve(ServerManagedFilePolicy.runtimeJarName(version)));
                Path report = paths.revalidateForMutation(workspace,
                    root.resolve(ServerManagedFilePolicy.buildReportName(version)));
                var identity = new RuntimeBuildEvidenceLoader().load(report).identity();
                String sourceVersion = selected.sourceVersionFor(version);
                if (!version.equals(identity.minecraftVersion()) || identity.target() != RuntimeTarget.SERVER
                    || !sourceVersion.equals(identity.officialSourceVersion())) {
                    throw new PatcherException("Retained SERVER runtime does not match the configured exact source");
                }
                var request = new ServerInstallRequest(version, sourceVersion, workspace, runtime, report,
                    identity.runtimeSHA256(), options.serverDirectory(), options.javaHome(),
                    options.acceptMinecraftEula(), ServerLauncherPlatform.WINDOWS);
                return new ServerInstallTransaction(paths).installLegacyExport(request, maximumMemoryGb);
            }).value();
    }
}
