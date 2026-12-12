package io.sculk.installer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.sculk.patcher.PatcherException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class InstallAllPublicationCoordinatorJUnitTest {
    @Test
    void serverFailureAfterClientCommitProducesExplicitPartialOutcome() {
        List<String> order = new ArrayList<>();
        PatcherException serverFailure = new PatcherException("server publication failed");

        PartialInstallException failure = assertThrows(
            PartialInstallException.class,
            () -> new InstallAllPublicationCoordinator().publish(
                () -> {
                    order.add("client");
                    return "client-result";
                },
                ignored -> InstallerEvent.artifact(
                    "client",
                    Path.of("installed-client.jar"),
                    "a".repeat(64)
                ),
                () -> {
                    order.add("server");
                    throw serverFailure;
                }
            )
        );

        assertEquals(List.of("client", "server"), order);
        assertSame(serverFailure, failure.getCause());
        assertEquals(List.of("artifact", "warning", "error"), failure.events().stream()
            .map(InstallerEvent::type)
            .toList());
        assertEquals(
            "PARTIAL_INSTALL",
            failure.events().get(1).fields().get("code").asString()
        );
    }

    @Test
    void identicalRetryAfterPartialClientCommitConvergesToTotalSuccess() {
        InstallAllPublicationCoordinator coordinator = new InstallAllPublicationCoordinator();
        AtomicInteger clientAttempts = new AtomicInteger();
        AtomicInteger serverAttempts = new AtomicInteger();
        List<String> order = new ArrayList<>();

        PatcherException firstServerFailure =
            new PatcherException("server publication failed after client commit");

        PartialInstallException first = assertThrows(
            PartialInstallException.class,
            () -> coordinator.publish(
                () -> {
                    int attempt = clientAttempts.incrementAndGet();
                    order.add("client-" + attempt);
                    return "client-committed";
                },
                ignored -> InstallerEvent.artifact(
                    "client",
                    Path.of("installed-client.jar"),
                    "c".repeat(64)
                ),
                () -> {
                    int attempt = serverAttempts.incrementAndGet();
                    order.add("server-" + attempt);
                    throw firstServerFailure;
                }
            )
        );

        assertSame(firstServerFailure, first.getCause());
        assertEquals(List.of("client-1", "server-1"), order);

        /*
         * The second invocation models the identical install-all retry after the
         * client side is already strongly verified. LauncherProfileInstaller's
         * allowExactExisting=true path returns this side as already complete,
         * allowing coordinated publication to continue to the server.
         */
        InstallAllPublicationCoordinator.Publication<String, String> retry =
            coordinator.publish(
                () -> {
                    int attempt = clientAttempts.incrementAndGet();
                    order.add("client-" + attempt + "-already-complete");
                    return "client-already-complete";
                },
                ignored -> InstallerEvent.artifact(
                    "client",
                    Path.of("installed-client.jar"),
                    "c".repeat(64)
                ),
                () -> {
                    int attempt = serverAttempts.incrementAndGet();
                    order.add("server-" + attempt);
                    return "server-committed";
                }
            );

        assertEquals("client-already-complete", retry.client());
        assertEquals("server-committed", retry.server());
        assertEquals(2, clientAttempts.get());
        assertEquals(2, serverAttempts.get());
        assertEquals(
            List.of(
                "client-1",
                "server-1",
                "client-2-already-complete",
                "server-2"
            ),
            order
        );
    }

    @Test
    void successfulPublicationRetainsBothTypedResults() {
        var result = new InstallAllPublicationCoordinator().publish(
            () -> "client",
            ignored -> InstallerEvent.artifact("client", Path.of("client.jar"), "b".repeat(64)),
            () -> 42
        );

        assertEquals("client", result.client());
        assertEquals(42, result.server());
        assertInstanceOf(Integer.class, result.server());
    }
}
