package io.sculk.patcher.release;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class RepositoryReleaseReadinessMain {
    private RepositoryReleaseReadinessMain() {
    }

    public static void main(final String[] args) {
        Options options = Options.parse(args);
        RepositoryReleaseReadinessResult result = new RepositoryReleaseReadinessService(
            new WorkspacePathValidator()
        ).evaluate(options.request());
        Path report = new WorkspacePathValidator().resolveInside(options.request().workspace(), options.report());
        try {
            Files.createDirectories(report.getParent());
            Files.writeString(report, result.toJson());
        } catch (IOException exception) {
            throw new PatcherException("Failed to write repository release-readiness report " + report, exception);
        }

        System.out.println(
            "Sculk " + result.sculkVersion()
                + " local operability: " + result.localOperability().status()
                + "; public distribution: " + result.publicDistribution().status()
                + " (recommended Minecraft " + result.recommendedMinecraftVersion() + ")"
        );
        RepositoryReleaseReadinessResult.Dimension required = options.requireLocalOperability()
            ? result.localOperability()
            : result.publicDistribution();
        if (required.status() == ReleaseReadinessStatus.BLOCKED) {
            String dimension = options.requireLocalOperability()
                ? "local operability"
                : "public distribution";
            throw new PatcherException(
                "Sculk " + dimension + " readiness is blocked: "
                    + String.join("; ", required.blockers())
            );
        }
    }

    private record Options(
        RepositoryReleaseReadinessRequest request,
        Path report,
        boolean requireLocalOperability
    ) {
        private static Options parse(final String[] args) {
            Path workspace = null;
            Path checksumManifest = null;
            Path report = Path.of("build", "reports", "sculk", "release-readiness.json");
            List<Path> artifacts = new ArrayList<>();
            boolean fullBuild = false;
            boolean tests = false;
            boolean java25 = false;
            boolean deterministic = false;
            boolean hygiene = false;
            String sourceRevision = "development-local";
            boolean requireLocalOperability = false;
            for (int index = 0; index < args.length; index++) {
                switch (args[index]) {
                    case "--workspace" -> workspace = Path.of(required(args, ++index, "--workspace"));
                    case "--checksum-manifest" ->
                        checksumManifest = Path.of(required(args, ++index, "--checksum-manifest"));
                    case "--artifact" -> artifacts.add(Path.of(required(args, ++index, "--artifact")));
                    case "--report" -> report = Path.of(required(args, ++index, "--report"));
                    case "--full-build-passed" -> fullBuild = true;
                    case "--tests-passed" -> tests = true;
                    case "--java25-runtime-gate-passed" -> java25 = true;
                    case "--deterministic-packaging-passed" -> deterministic = true;
                    case "--workspace-hygiene-passed" -> hygiene = true;
                    case "--source-revision" ->
                        sourceRevision = required(args, ++index, "--source-revision");
                    case "--require" -> {
                        String requirement = required(args, ++index, "--require");
                        if ("local-operability".equals(requirement)) {
                            requireLocalOperability = true;
                        } else if ("public-distribution".equals(requirement)) {
                            requireLocalOperability = false;
                        } else {
                            throw new PatcherException(
                                "--require must be local-operability or public-distribution"
                            );
                        }
                    }
                    default -> throw new PatcherException("Unknown release-readiness argument: " + args[index]);
                }
            }
            if (workspace == null || checksumManifest == null || artifacts.isEmpty()) {
                throw new PatcherException(
                    "release readiness requires --workspace, --checksum-manifest, and at least one --artefact"
                );
            }
            return new Options(
                new RepositoryReleaseReadinessRequest(
                    workspace,
                    checksumManifest,
                    artifacts,
                    fullBuild,
                    tests,
                    java25,
                    deterministic,
                    hygiene,
                    sourceRevision
                ),
                report,
                requireLocalOperability
            );
        }

        private static String required(final String[] args, final int index, final String option) {
            if (index >= args.length) {
                throw new PatcherException(option + " requires a value");
            }
            return args[index];
        }
    }
}
