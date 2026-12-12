package io.sculk.installer;

import java.util.function.Function;
import java.util.function.Supplier;

final class InstallAllPublicationCoordinator {
    <C, S> Publication<C, S> publish(
        final Supplier<C> clientAction,
        final Function<C, InstallerEvent> committedClientEvent,
        final Supplier<S> serverAction
    ) {
        C client = clientAction.get();
        InstallerEvent clientEvent = committedClientEvent.apply(client);
        try {
            return new Publication<>(client, serverAction.get());
        } catch (RuntimeException failure) {
            throw new PartialInstallException(clientEvent, failure);
        }
    }

    record Publication<C, S>(C client, S server) {
    }
}
