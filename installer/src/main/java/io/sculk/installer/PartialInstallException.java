package io.sculk.installer;

import io.sculk.patcher.PatcherException;
import java.util.List;

final class PartialInstallException extends PatcherException {
    private final List<InstallerEvent> events;

    PartialInstallException(final InstallerEvent committedClient, final RuntimeException cause) {
        super(
            "Sculk --all completed the client publication but the server publication failed",
            cause
        );
        this.events = List.of(
            committedClient,
            InstallerEvent.warning(
                "PARTIAL_INSTALL",
                "The client is installed; the server was not installed. Review the failure before retrying."
            ),
            InstallerEvent.error("SERVER_INSTALL_FAILED", cause.getMessage())
        );
    }

    List<InstallerEvent> events() {
        return this.events;
    }

    PartialInstallException(
        final List<String> completedVersions,
        final List<InstallerEvent> committedEvents,
        final RuntimeException cause
    ) {
        super("Sculk batch installation stopped; completed versions: " + completedVersions
            + ". Committed installations were preserved", cause);
        var events = new java.util.ArrayList<>(committedEvents);
        if (cause instanceof PartialInstallException partial) {
            events.addAll(partial.events());
        }
        events.add(InstallerEvent.warning("PARTIAL_INSTALL", getMessage()));
        this.events = List.copyOf(events);
    }
}
