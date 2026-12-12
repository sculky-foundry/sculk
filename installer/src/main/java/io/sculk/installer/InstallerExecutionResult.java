package io.sculk.installer;

import java.util.List;

record InstallerExecutionResult(
    InstallerExitCode exitCode,
    String standardOutput,
    List<String> deprecationDiagnostics,
    RuntimeException failure,
    List<InstallerEvent> events,
    boolean jsonEvents
) {
    InstallerExecutionResult {
        standardOutput = standardOutput == null ? "" : standardOutput;
        deprecationDiagnostics = List.copyOf(deprecationDiagnostics);
        events = List.copyOf(events);
        if (failure != null && exitCode == InstallerExitCode.SUCCESS) {
            throw new IllegalArgumentException("Successful installer commands cannot carry a failure");
        }
    }

    static InstallerExecutionResult success() {
        return success("");
    }

    static InstallerExecutionResult success(final String output) {
        return new InstallerExecutionResult(
            InstallerExitCode.SUCCESS,
            output,
            List.of(),
            null,
            List.of(),
            false
        );
    }

    static InstallerExecutionResult verificationFailed(final String output) {
        return new InstallerExecutionResult(
            InstallerExitCode.COMMAND_FAILED,
            output,
            List.of(),
            null,
            List.of(),
            false
        );
    }

    static InstallerExecutionResult commandFailed(final RuntimeException failure) {
        return failed(InstallerExitCode.COMMAND_FAILED, failure);
    }

    static InstallerExecutionResult failed(
        final InstallerExitCode exitCode,
        final RuntimeException failure
    ) {
        return new InstallerExecutionResult(
            exitCode,
            "",
            List.of(),
            failure,
            List.of(),
            false
        );
    }

    InstallerExecutionResult withDiagnostics(final List<String> diagnostics) {
        return new InstallerExecutionResult(
            this.exitCode,
            this.standardOutput,
            diagnostics,
            this.failure,
            this.events,
            this.jsonEvents
        );
    }

    InstallerExecutionResult withEvents(final List<InstallerEvent> nextEvents) {
        List<InstallerEvent> combined = new java.util.ArrayList<>(this.events);
        combined.addAll(nextEvents);
        return new InstallerExecutionResult(
            this.exitCode,
            this.standardOutput,
            this.deprecationDiagnostics,
            this.failure,
            combined,
            this.jsonEvents
        );
    }

    InstallerExecutionResult withLeadingEvents(final List<InstallerEvent> leadingEvents) {
        List<InstallerEvent> combined = new java.util.ArrayList<>(leadingEvents);
        combined.addAll(this.events);
        return new InstallerExecutionResult(
            this.exitCode,
            this.standardOutput,
            this.deprecationDiagnostics,
            this.failure,
            combined,
            this.jsonEvents
        );
    }

    InstallerExecutionResult withJSONEvents(final boolean enabled) {
        return new InstallerExecutionResult(
            this.exitCode,
            this.standardOutput,
            this.deprecationDiagnostics,
            this.failure,
            this.events,
            enabled
        );
    }

    boolean succeeded() {
        return this.exitCode == InstallerExitCode.SUCCESS;
    }
}
