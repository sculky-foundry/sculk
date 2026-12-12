package io.sculk.patcher.server;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

@FunctionalInterface
interface ServerFileMover {
    boolean move(Path source, Path target, boolean replaceExisting) throws IOException;

    ServerFileMover DEFAULT = (source, target, replaceExisting) -> {
        try {
            if (replaceExisting) {
                Files.move(
                    source,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                );
            } else {
                Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
            }
            return true;
        } catch (AtomicMoveNotSupportedException exception) {
            if (replaceExisting) {
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.move(source, target);
            }
            return false;
        }
    };
}
