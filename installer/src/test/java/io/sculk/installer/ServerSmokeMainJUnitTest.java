package io.sculk.installer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(15)
final class ServerSmokeMainJUnitTest {
    @TempDir Path root;

    @Test void disposableServerConfiguresBothLicenceGatesFromOneExplicitDecision() throws Exception {
        Path pending = this.root.resolve("pending");
        ServerSmokeMain.prepareDisposableServer(pending, false);
        assertEquals("EULA=FALSE\n", Files.readString(pending.resolve("EULA.md")));
        assertEquals("eula=false\n", Files.readString(pending.resolve("eula.txt")));
        assertThrows(FileAlreadyExistsException.class,
            () -> ServerSmokeMain.prepareDisposableServer(pending, true));
        assertEquals("EULA=FALSE\n", Files.readString(pending.resolve("EULA.md")));

        Path accepted = this.root.resolve("accepted-fixture");
        ServerSmokeMain.prepareDisposableServer(accepted, true);
        assertEquals("EULA=TRUE\n", Files.readString(accepted.resolve("EULA.md")));
        assertEquals("eula=true\n", Files.readString(accepted.resolve("eula.txt")));
        assertTrue(Files.readString(accepted.resolve("server.properties")).contains("server-ip=127.0.0.1\n"));
    }

    @Test void diagnosticProtocolSavesReopensAndReapsItsOwnChild() throws Exception {
        Path log = this.root.resolve("first.log");
        ServerSmokeMain.runRound(command("normal"), this.root, log, Duration.ofSeconds(5));
        assertEquals("synthetic world", Files.readString(this.root.resolve("level.dat")));
        ServerSmokeMain.runRound(command("normal"), this.root, this.root.resolve("reopen.log"), Duration.ofSeconds(5));
        assertTrue(Files.readString(log).contains("Stopping server"));
    }

    @Test void startupTimeoutReapsOnlyTheLaunchedChild() throws Exception {
        assertThrows(PatcherException.class, () -> ServerSmokeMain.runRound(command("hang"),
            this.root, this.root.resolve("hang.log"), Duration.ofMillis(400)));
        long pid = Long.parseLong(Files.readString(this.root.resolve("child.pid")));
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
    }

    private static List<String> command(String mode) {
        Path executable = Path.of(System.getProperty("java.home"), "bin",
            System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        String classpath = java.util.Arrays.stream(System.getProperty("java.class.path").split(java.io.File.pathSeparator))
            .map(value -> Path.of(value).toAbsolutePath().toString()).collect(java.util.stream.Collectors.joining(java.io.File.pathSeparator));
        return List.of(executable.toString(), "-cp", classpath, SyntheticServer.class.getName(), mode);
    }

    // Tests the driver protocol, never Minecraft or publication evidence.
    public static final class SyntheticServer {
        public static void main(String[] args) throws Exception {
            Files.writeString(Path.of("child.pid"), Long.toString(ProcessHandle.current().pid()));
            if (args[0].equals("hang")) { Thread.sleep(30_000); return; }
            System.out.println("Done (synthetic fixture)");
            try (var input = new java.util.Scanner(System.in)) {
                while (input.hasNextLine()) {
                    String line = input.nextLine();
                    if (line.equals("save-all flush")) Files.writeString(Path.of("level.dat"), "synthetic world");
                    if (line.equals("stop")) { System.out.println("Stopping server"); return; }
                }
            }
        }
    }
}
