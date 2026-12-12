package io.sculk.patcher.adapter;

import java.util.Locale;

public record OverlayABI(
    ScreenAccess screenAccess,
    ChunkPacketAccessor chunkPacketAccessor,
    WindowIconResources windowIconResources,
    MeshQueue meshQueue
) {
    public enum ScreenAccess {
        MINECRAFT_SCREEN_FIELD("minecraft-screen-field"),
        GUI_SCREEN_METHOD("gui-screen-method"),
        NONE("none");

        private final String id;

        ScreenAccess(final String id) {
            this.id = id;
        }

        public static ScreenAccess parse(final String value) {
            return parseEnum(values(), value, ScreenAccess::id, "screenAccess");
        }

        public String id() {
            return this.id;
        }
    }

    public enum ChunkPacketAccessor {
        GET_CHUNK_DATA("get-chunk-data"),
        CHUNK_DATA("chunk-data"),
        NONE("none");

        private final String id;

        ChunkPacketAccessor(final String id) {
            this.id = id;
        }

        public static ChunkPacketAccessor parse(final String value) {
            return parseEnum(values(), value, ChunkPacketAccessor::id, "chunkPacketAccessor");
        }

        public String id() {
            return this.id;
        }
    }

    public enum WindowIconResources {
        PACK_RESOURCES("pack-resources"),
        PACK_METADATA_RESOURCES("pack-metadata-resources"),
        NONE("none");

        private final String id;

        WindowIconResources(final String id) {
            this.id = id;
        }

        public static WindowIconResources parse(final String value) {
            return parseEnum(values(), value, WindowIconResources::id, "windowIconResources");
        }

        public String id() {
            return this.id;
        }
    }

    public enum MeshQueue {
        COMPILE_TASK_DYNAMIC_QUEUE("compile-task-dynamic-queue"),
        SECTION_TASK_DYNAMIC_QUEUE("section-task-dynamic-queue"),
        SECTION_TASK_BOOLEAN_CANCELLATION_QUEUE("section-task-boolean-cancellation-queue"),
        NONE("none");

        private final String id;

        MeshQueue(final String id) {
            this.id = id;
        }

        public static MeshQueue parse(final String value) {
            return parseEnum(values(), value, MeshQueue::id, "meshQueue");
        }

        public String id() {
            return this.id;
        }
    }

    public boolean isNone() {
        return this.screenAccess == ScreenAccess.NONE
            && this.chunkPacketAccessor == ChunkPacketAccessor.NONE
            && this.windowIconResources == WindowIconResources.NONE
            && this.meshQueue == MeshQueue.NONE;
    }

    private static <T> T parseEnum(
        final T[] values,
        final String value,
        final java.util.function.Function<T, String> id,
        final String field
    ) {
        String normalized = value.toLowerCase(Locale.ROOT);
        for (T candidate : values) {
            if (id.apply(candidate).equals(normalized)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("Unsupported exact-adapter " + field + ": " + value);
    }
}
