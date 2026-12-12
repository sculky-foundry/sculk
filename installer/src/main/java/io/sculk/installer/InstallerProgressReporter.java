package io.sculk.installer;

@FunctionalInterface
interface InstallerProgressReporter {
    void report(int percent, String message);

    static InstallerProgressReporter noOp() {
        return (percent, message) -> { };
    }
}
