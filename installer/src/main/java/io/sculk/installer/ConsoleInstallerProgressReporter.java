package io.sculk.installer;

import java.io.PrintStream;
import java.util.Objects;

final class ConsoleInstallerProgressReporter implements InstallerProgressReporter {
    private final PrintStream output;
    private int lastPercent = -1;

    ConsoleInstallerProgressReporter(final PrintStream output) {
        this.output = Objects.requireNonNull(output, "output");
    }

    @Override
    public void report(final int percent, final String message) {
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException("Progress percent must be between 0 and 100");
        }
        if (percent < this.lastPercent) {
            throw new IllegalArgumentException("Progress percent must not move backwards");
        }
        if (percent == this.lastPercent) {
            return;
        }
        this.lastPercent = percent;
        this.output.println(message);
    }
}
