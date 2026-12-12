package io.sculk.patcher.artifact;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class WorkspaceHygieneMain {
    private WorkspaceHygieneMain() {
    }

    public static void main(final String[] args) {
        Options options = Options.parse(args);
        WorkspacePathValidator pathValidator = new WorkspacePathValidator();
        WorkspaceArtifactManager manager = new WorkspaceArtifactManager(options.workspace(), pathValidator);
        WorkspaceHygienePolicy policy = new WorkspaceHygienePolicy(options.workspace(), pathValidator);
        ArtifactRetentionPolicy retention = options.retainedPaths().isEmpty()
            ? ArtifactRetentionPolicy.KEEP_NO_LOCAL_OUTPUT
            : ArtifactRetentionPolicy.KEEP_REQUESTED_RUNTIME_OUTPUT;
        WorkspaceHygieneReport report;
        try (WorkspaceMutationLock ignored = options.apply() ? manager.acquireWorkspaceLock() : null) {
            switch (options.mode()) {
                case "purge" -> report = policy.purge(
                    "purgeMinecraftArtifacts",
                    retention,
                    options.retainedPaths(),
                    !options.apply()
                );
                case "verify" -> report = policy.verifyClean(
                    "verifyNoMinecraftArtifacts",
                    retention,
                    options.retainedPaths()
                );
                case "hygiene" -> {
                    List<Path> recovered = options.apply()
                        ? manager.recoverInterruptedTransactions()
                        : List.of();
                    WorkspaceHygieneReport purge = policy.purge(
                        "workspaceHygiene",
                        retention,
                        options.retainedPaths(),
                        !options.apply()
                    );
                    WorkspaceHygieneReport verify = options.apply()
                        ? policy.verifyClean(
                            "workspaceHygiene",
                            retention,
                            options.retainedPaths()
                        )
                        : policy.verify(
                            "workspaceHygiene",
                            retention,
                            options.retainedPaths()
                        );
                    List<Path> removed = new ArrayList<>(recovered);
                    removed.addAll(purge.removedPaths());
                    report = new WorkspaceHygieneReport(
                        "workspaceHygiene",
                        !options.apply(),
                        removed,
                        verify.retainedPaths(),
                        verify.forbiddenPaths(),
                        List.of()
                    );
                }
                default -> throw new PatcherException("Unknown workspace hygiene mode: " + options.mode());
            }
            writeReport(options, pathValidator, report);
            System.out.print(report.toJson());
            if (options.apply() && !report.clean()) {
                throw new PatcherException("Workspace hygiene did not produce a clean workspace");
            }
        }
    }

    private static void writeReport(
        final Options options,
        final WorkspacePathValidator pathValidator,
        final WorkspaceHygieneReport report
    ) {
        Path reportPath = options.report() == null
            ? pathValidator.resolveInside(options.workspace(), Path.of("build", "reports", "sculk", "workspace-hygiene.json"))
            : pathValidator.resolveInside(options.workspace(), options.report());
        try {
            Files.createDirectories(reportPath.getParent());
            Files.writeString(reportPath, report.toJson());
        } catch (IOException exception) {
            throw new PatcherException("Failed to write workspace hygiene report " + reportPath, exception);
        }
    }

    private record Options(Path workspace, String mode, boolean apply, Path report, Set<Path> retainedPaths) {
        private static Options parse(final String[] args) {
            Path workspace = Path.of("").toAbsolutePath().normalize();
            String mode = "verify";
            boolean apply = false;
            Path report = null;
            Set<Path> retainedPaths = new java.util.LinkedHashSet<>();
            for (int index = 0; index < args.length; index++) {
                switch (args[index]) {
                    case "--workspace" -> workspace = Path.of(required(args, ++index, "--workspace")).toAbsolutePath().normalize();
                    case "--mode" -> mode = required(args, ++index, "--mode");
                    case "--report" -> report = Path.of(required(args, ++index, "--report"));
                    case "--apply" -> apply = true;
                    case "--retain-runtime-version" -> {
                        String version = required(args, ++index, "--retain-runtime-version");
                        if (!version.matches("[0-9]+\\.[0-9]+(?:\\.[0-9]+)?")) {
                            throw new PatcherException("Retained runtime version must be an exact numeric release id: " + version);
                        }
                        for (RuntimeTarget target : RuntimeTarget.values()) {
                            retainedPaths.add(WorkspaceArtifactPaths.runtimeOutputRoot().resolve(version).resolve(target.id()));
                        }
                    }
                    default -> throw new PatcherException("Unknown workspace hygiene argument: " + args[index]);
                }
            }
            return new Options(workspace, mode, apply, report, Set.copyOf(retainedPaths));
        }

        private static String required(final String[] args, final int index, final String option) {
            if (index >= args.length) {
                throw new PatcherException(option + " requires a value");
            }
            return args[index];
        }
    }
}
