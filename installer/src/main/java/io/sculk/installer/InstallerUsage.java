package io.sculk.installer;

import io.sculk.patcher.RuntimeTargetCompatibilityParser;

final class InstallerUsage {
    private InstallerUsage() {
    }

    static String text() {
        return """
            Usage:
              Sculk --preflight --version 26.2 --target <client|server|all> [destination options]
              Sculk --dry-run --version 26.2 --target all
              Sculk --patch-dry-run --version 26.2 --target client
              Sculk --build-local-runtime --version 26.2 --target server
              Sculk --build-local-runtime --version all --target all [--experimental] [--minecraft-dir <verification libraries>]
              Sculk --inspect-targets --version 26.2 --target client [--class <name>] [--method <name>] [--bytecode] [--write-report]
              Sculk --launcher-profile-dry-run --version 26.2 [--minecraft-dir <path>] [--reinstall]
              Sculk --install-client --version 26.2 [--minecraft-dir <path>] [--repair|--reinstall]
              Sculk --install-server --version 26.2 [--server-dir <path>] [--java-home <path>] [--accept-minecraft-eula]
              Sculk --install-all --version 26.2 [client options] [server options]
              Sculk --install-all --version all [--experimental] [--repair|--reinstall] [--minecraft-dir <path>] [--server-dir <parent path>]
              Sculk verify [--version 26.2] [--target client|server|all] [--server-dir <path>] [--strict]
              Sculk repair-plan [--version 26.2] [--target client|server|all] [--server-dir <path>]
              Sculk remove-dry-run [--version 26.2]
              Sculk release-status --version 26.2 --target client|server
              Sculk --discover-releases [--from-version 26.1]

            Public targets:
              client                    Complete client, including its integrated logical server.
              server                    Dedicated server runtime.

            Target selector:
              all                       Both public targets.

            Version selector:
              --version all             Build or install every configured release; --experimental includes PREVIEW.
              --install-all             Installs CLIENT profiles and SERVER distributions for the selected version(s).
              --server-dir with all     Parent directory for separate sculk-<version>-server instances.
              Default server root       <user home>/.sculk/servers/; server installations must stay outside the source workspace.

            Compatibility:
              --legacy-target <name>    Explicitly map a deprecated target name until %s.
              --json-events             Emit one machine-readable JSON object per output line.

            Artifact policy:
              Official Mojang inputs are verified ephemeral leases and are removed after every command.
              --build-local-runtime retains only its requested runtime output.
              Install, inspect, patch, verify, repair, and release flows retain no official input.
            """.formatted(RuntimeTargetCompatibilityParser.REMOVAL_VERSION);
    }
}
