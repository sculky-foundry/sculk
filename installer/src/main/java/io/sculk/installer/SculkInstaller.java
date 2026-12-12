package io.sculk.installer;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.manifest.UnsupportedVersionException;
import java.util.Arrays;

public final class SculkInstaller {
    private SculkInstaller() {
    }

    public static void main(final String[] args) {
        boolean jsonEvents = Arrays.asList(args).contains("--json-events");
        InstallerProgressReporter progress = jsonEvents
            ? InstallerProgressReporter.noOp()
            : new ConsoleInstallerProgressReporter(System.out);
        InstallerExecutionResult result = run(args, progress);
        new InstallerConsoleRenderer().render(result, System.out, System.err);
        if (!result.succeeded()) {
            System.exit(result.exitCode().value());
        }
    }

    static InstallerExecutionResult run(final String[] args) {
        return run(args, InstallerProgressReporter.noOp());
    }

    static InstallerExecutionResult run(
        final String[] args,
        final InstallerProgressReporter progress
    ) {
        boolean jsonEvents = Arrays.asList(args).contains("--json-events");
        final InstallerArgumentsParser.ParseResult parsed;
        try {
            parsed = new InstallerArgumentsParser().parse(args);
        } catch (IllegalArgumentException exception) {
            return InstallerExecutionResult.failed(InstallerExitCode.USAGE_ERROR, exception)
                .withJSONEvents(jsonEvents);
        } catch (PatcherException exception) {
            return InstallerExecutionResult.commandFailed(exception)
                .withJSONEvents(jsonEvents);
        }

        try {
            InstallerExecutionResult result = new InstallerCommandHandler(progress).handle(parsed.command());
            return result
                .withDiagnostics(parsed.deprecationDiagnostics())
                .withJSONEvents(parsed.command().options().jsonEvents());
        } catch (UnsupportedVersionException exception) {
            return InstallerExecutionResult.failed(
                InstallerExitCode.RELEASE_OR_TARGET_UNAVAILABLE,
                exception
            ).withDiagnostics(parsed.deprecationDiagnostics())
                .withJSONEvents(parsed.command().options().jsonEvents());
        } catch (IllegalArgumentException exception) {
            return InstallerExecutionResult.failed(InstallerExitCode.USAGE_ERROR, exception)
                .withDiagnostics(parsed.deprecationDiagnostics())
                .withJSONEvents(parsed.command().options().jsonEvents());
        } catch (PartialInstallException exception) {
            return InstallerExecutionResult.commandFailed(exception)
                .withEvents(exception.events())
                .withDiagnostics(parsed.deprecationDiagnostics())
                .withJSONEvents(parsed.command().options().jsonEvents());
        } catch (PatcherException exception) {
            return InstallerExecutionResult.commandFailed(exception)
                .withDiagnostics(parsed.deprecationDiagnostics())
                .withJSONEvents(parsed.command().options().jsonEvents());
        }
    }
}
