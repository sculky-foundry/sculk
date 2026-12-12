package io.sculk.installer;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

final class InstallerConsoleRenderer {
    void render(
        final InstallerExecutionResult result,
        final PrintStream standardOutput,
        final PrintStream standardError
    ) {
        if (result.jsonEvents()) {
            renderJSONEvents(result, standardOutput, standardError);
            return;
        }

        result.deprecationDiagnostics().forEach(message ->
            standardError.println("Sculk warning: " + message)
        );
        if (!result.standardOutput().isEmpty()) {
            standardOutput.print(result.standardOutput());
            if (!result.standardOutput().endsWith(System.lineSeparator())) {
                standardOutput.println();
            }
        }
        if (result.failure() != null) {
            renderFailure(result.failure(), standardError);
        }
    }

    private static void renderJSONEvents(
        final InstallerExecutionResult result,
        final PrintStream standardOutput,
        final PrintStream standardError
    ) {
        List<InstallerEvent> events = new ArrayList<>();
        result.events().stream()
            .filter(event -> !"result".equals(event.type()))
            .forEach(events::add);
        result.deprecationDiagnostics().forEach(message ->
            events.add(InstallerEvent.warning("DEPRECATED_ARGUMENT", message))
        );
        if (result.failure() != null) {
            events.add(InstallerEvent.error(
                result.exitCode().eventCode(),
                result.failure().getMessage()
            ));
        }
        events.add(InstallerEvent.result(
            result.succeeded() ? "success" : "failed",
            result.exitCode().value(),
            result.standardOutput()
        ));
        events.forEach(event -> standardOutput.println(event.toJSONLine()));

        if (result.failure() != null) {
            renderFailure(result.failure(), standardError);
        }
    }

    private static void renderFailure(final RuntimeException exception, final PrintStream output) {
        StringBuilder message = new StringBuilder("Sculk operation failed: ")
            .append(publicExceptionName(exception))
            .append(": ")
            .append(singleLineMessage(exception));
        Throwable cause = exception.getCause();
        while (cause != null) {
            message.append("; caused by ")
                .append(publicExceptionName(cause))
                .append(": ")
                .append(singleLineMessage(cause));
            cause = cause.getCause();
        }
        for (Throwable suppressed : exception.getSuppressed()) {
            message.append("; cleanup failed with ")
                .append(publicExceptionName(suppressed))
                .append(": ")
                .append(singleLineMessage(suppressed));
        }
        output.println(message.append('.'));
    }

    private static String singleLineMessage(final Throwable exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return "No additional details were provided";
        }
        return message.replace('\r', ' ').replace('\n', ' ').replaceAll("[.!?]+$", "");
    }

    private static String publicExceptionName(final Throwable exception) {
        String simpleName = exception.getClass().getSimpleName();
        return simpleName.contains("Patcher") || simpleName.contains("Installer")
            ? "SculkError"
            : simpleName.isBlank() ? "RuntimeException" : simpleName;
    }
}
