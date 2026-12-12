package io.sculk.installer;

import java.util.List;

record InstallerPreflightResult(String description, List<InstallerEvent> events) {
    InstallerPreflightResult {
        events = List.copyOf(events);
    }
}
