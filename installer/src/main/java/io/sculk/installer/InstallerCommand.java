package io.sculk.installer;

sealed interface InstallerCommand
    permits InstallerCommand.Help,
        InstallerCommand.Preflight,
        InstallerCommand.DryRun,
        InstallerCommand.PatchDryRun,
        InstallerCommand.BuildLocalRuntime,
        InstallerCommand.InspectTargets,
        InstallerCommand.LauncherProfileDryRun,
        InstallerCommand.InstallClient,
        InstallerCommand.InstallServer,
        InstallerCommand.InstallAll,
        InstallerCommand.Verify,
        InstallerCommand.RepairPlan,
        InstallerCommand.RemoveDryRun,
        InstallerCommand.ReleaseStatus,
        InstallerCommand.DiscoverReleases {

    InstallerCommandOptions options();

    record Help(InstallerCommandOptions options) implements InstallerCommand {
    }

    record Preflight(
        InstallerCommandOptions options,
        InstallerServerOptions serverOptions
    ) implements InstallerCommand {
    }

    record DryRun(InstallerCommandOptions options) implements InstallerCommand {
    }

    record PatchDryRun(InstallerCommandOptions options) implements InstallerCommand {
    }

    record BuildLocalRuntime(InstallerCommandOptions options) implements InstallerCommand {
    }

    record InspectTargets(InstallerCommandOptions options) implements InstallerCommand {
    }

    record LauncherProfileDryRun(InstallerCommandOptions options) implements InstallerCommand {
    }

    record InstallClient(InstallerCommandOptions options) implements InstallerCommand {
    }

    record InstallServer(
        InstallerCommandOptions options,
        InstallerServerOptions serverOptions
    ) implements InstallerCommand {
    }

    record InstallAll(
        InstallerCommandOptions options,
        InstallerServerOptions serverOptions
    ) implements InstallerCommand {
    }

    record Verify(InstallerCommandOptions options) implements InstallerCommand {
    }

    record RepairPlan(InstallerCommandOptions options) implements InstallerCommand {
    }

    record RemoveDryRun(InstallerCommandOptions options) implements InstallerCommand {
    }

    record ReleaseStatus(InstallerCommandOptions options) implements InstallerCommand {
    }

    record DiscoverReleases(InstallerCommandOptions options) implements InstallerCommand {
    }
}
