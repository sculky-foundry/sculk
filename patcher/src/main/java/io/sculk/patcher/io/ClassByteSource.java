package io.sculk.patcher.io;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Map;
import java.util.Objects;

@FunctionalInterface
public interface ClassByteSource {
    byte[] findClassBytes(String classEntry);

    default InputStream openClass(final String classEntry) {
        byte[] bytes = this.findClassBytes(classEntry);
        return bytes == null ? null : new ByteArrayInputStream(bytes);
    }

    static ClassByteSource fromMap(final Map<String, byte[]> classEntries) {
        Objects.requireNonNull(classEntries, "classEntries");
        return classEntries::get;
    }

    static ClassByteSource compose(final Iterable<? extends ClassByteSource> sources) {
        Objects.requireNonNull(sources, "sources");
        return classEntry -> {
            for (ClassByteSource source : sources) {
                byte[] bytes = Objects.requireNonNull(source, "classByteSource").findClassBytes(classEntry);
                if (bytes != null) {
                    return bytes;
                }
            }
            return null;
        };
    }
}
