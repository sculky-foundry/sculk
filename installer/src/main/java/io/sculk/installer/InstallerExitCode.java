package io.sculk.installer;

enum InstallerExitCode {
    SUCCESS(0),
    COMMAND_FAILED(1, "INSTALLATION_FAILED"),
    USAGE_ERROR(2, "USAGE_ERROR"),
    ENVIRONMENT_UNAVAILABLE(3, "ENVIRONMENT_UNAVAILABLE"),
    INTEGRITY_OR_SECURITY_FAILURE(4, "INTEGRITY_OR_SECURITY_FAILURE"),
    USER_CANCELLED(5, "USER_CANCELLED"),
    RELEASE_OR_TARGET_UNAVAILABLE(6, "RELEASE_OR_TARGET_UNAVAILABLE");

    private final int value;
    private final String eventCode;

    InstallerExitCode(final int value) {
        this(value, "SUCCESS");
    }

    InstallerExitCode(final int value, final String eventCode) {
        this.value = value;
        this.eventCode = eventCode;
    }

    int value() {
        return this.value;
    }

    String eventCode() {
        return this.eventCode;
    }
}
