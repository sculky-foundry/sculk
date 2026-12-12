package io.sculk.overlay.logicalserver.runtime;

import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

public final class SculkChunkPacketEncodingPipeline {
    static final long MEBIBYTE = 1024L * 1024L;
    static final int MINIMUM_PARALLEL_SERIALIZED_BYTES =
        SculkAdaptiveParallelPolicy.MINIMUM_WORKLOAD_BYTES;
    static final int TARGET_BYTES_PER_WORKER = 32 * 1024;
    static final long MINIMUM_HEAP_HEADROOM_BYTES = 128L * MEBIBYTE;
    static final long MAXIMUM_HEAP_HEADROOM_BYTES = 512L * MEBIBYTE;
    static final long MINIMUM_TRANSIENT_RESERVATION_BYTES = 8L * MEBIBYTE;

    private SculkChunkPacketEncodingPipeline() {
    }

    public static void extractChunkData(
        final FriendlyByteBuf target,
        final LevelChunk chunk
    ) {
        encodeChunkData(target, chunk, SculkLogicalServerParallelRuntimeManager.activeRuntimeForCurrentThread());
    }

    static void encodeChunkData(
        final FriendlyByteBuf target,
        final LevelChunk chunk,
        final SculkLogicalServerParallelRuntime runtime
    ) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(chunk, "chunk");
        LevelChunkSection[] sourceSections = chunk.getSections();
        int[] serializedSizes = serializedSizes(sourceSections);
        int serializedBytes = totalBytes(serializedSizes);
        int taskCount = runtime == null
            ? 1
            : workerTaskCount(runtime.workerCount(), sourceSections.length, serializedBytes);
        Runtime heap = Runtime.getRuntime();
        boolean candidate = runtime != null
            && taskCount >= 2
            && runtime.canPrepareDetachedBatch(taskCount)
            && hasHeapHeadroom(
                heap.maxMemory(),
                heap.totalMemory(),
                heap.freeMemory(),
                transientReservationBytes(serializedBytes)
            );
        boolean parallel = candidate && runtime.shouldParallelizeChunkPacketEncoding(serializedBytes);
        long started = System.nanoTime();
        try {
            if (parallel) {
                writeParallel(target, chunk, sourceSections, serializedSizes, serializedBytes, taskCount, runtime);
            } else {
                writeSerial(target, sourceSections);
            }
            requireTargetFilled(target);
        } finally {
            if (candidate) {
                runtime.recordChunkPacketEncoding(
                    parallel,
                    serializedBytes,
                    System.nanoTime() - started
                );
            }
        }
    }

    static int workerTaskCount(
        final int workerCount,
        final int sectionCount,
        final int serializedBytes
    ) {
        if (workerCount < 1 || sectionCount < 0 || serializedBytes < 0) {
            throw new IllegalArgumentException("Worker, section, and byte counts must be non-negative");
        }
        if (sectionCount < 2 || serializedBytes < MINIMUM_PARALLEL_SERIALIZED_BYTES) {
            return 1;
        }
        int byPayload = Math.max(2, Math.ceilDiv(serializedBytes, TARGET_BYTES_PER_WORKER));
        return Math.min(Math.min(workerCount, sectionCount), byPayload);
    }

    static long transientReservationBytes(final int serializedBytes) {
        if (serializedBytes < 0) {
            throw new IllegalArgumentException("Serialised byte count must not be negative");
        }
        return Math.max(MINIMUM_TRANSIENT_RESERVATION_BYTES, (long) serializedBytes * 8L);
    }

    static boolean hasHeapHeadroom(
        final long maximumHeapBytes,
        final long committedHeapBytes,
        final long freeCommittedHeapBytes,
        final long reservationBytes
    ) {
        if (maximumHeapBytes < 0L
            || committedHeapBytes < 0L
            || freeCommittedHeapBytes < 0L
            || reservationBytes < 0L) {
            throw new IllegalArgumentException("Heap and reservation values must not be negative");
        }
        long usedHeapBytes = Math.max(0L, committedHeapBytes - freeCommittedHeapBytes);
        long availableHeapBytes = Math.max(0L, maximumHeapBytes - usedHeapBytes);
        long proportionalHeadroom = maximumHeapBytes / 8L;
        long requiredHeadroom = Math.max(
            MINIMUM_HEAP_HEADROOM_BYTES,
            Math.min(MAXIMUM_HEAP_HEADROOM_BYTES, proportionalHeadroom)
        );
        return reservationBytes <= availableHeapBytes
            && availableHeapBytes - reservationBytes >= requiredHeadroom;
    }

    private static void writeSerial(
        final FriendlyByteBuf target,
        final LevelChunkSection[] sections
    ) {
        for (LevelChunkSection section : sections) {
            section.write(target);
        }
    }

    private static void writeParallel(
        final FriendlyByteBuf target,
        final LevelChunk chunk,
        final LevelChunkSection[] sourceSections,
        final int[] serializedSizes,
        final int serializedBytes,
        final int taskCount,
        final SculkLogicalServerParallelRuntime runtime
    ) {
        LevelChunkSection[] detachedSections = new LevelChunkSection[sourceSections.length];
        for (int index = 0; index < sourceSections.length; index++) {
            detachedSections[index] = Objects.requireNonNull(
                sourceSections[index].copy(),
                "LevelChunkSection.copy()"
            );
            if (detachedSections[index].getSerializedSize() != serializedSizes[index]) {
                throw new IllegalStateException("Detached chunk section changed serialised size");
            }
        }

        List<int[]> ranges = partition(serializedSizes, serializedBytes, taskCount);
        List<Supplier<byte[]>> preparations = new ArrayList<>(ranges.size());
        for (int[] range : ranges) {
            preparations.add(() -> serializeRange(detachedSections, serializedSizes, range));
        }
        List<byte[]> encodedRanges = runtime.prepareDetachedBatch(
            "chunk-packet-" + chunk.getPos().x() + "-" + chunk.getPos().z(),
            preparations,
            () -> {
                List<byte[]> fallback = new ArrayList<>(ranges.size());
                for (int[] range : ranges) {
                    fallback.add(serializeRange(detachedSections, serializedSizes, range));
                }
                return fallback;
            }
        );
        for (byte[] encodedRange : encodedRanges) {
            target.writeBytes(encodedRange);
        }
    }

    private static byte[] serializeRange(
        final LevelChunkSection[] sections,
        final int[] serializedSizes,
        final int[] range
    ) {
        int size = 0;
        for (int index = range[0]; index < range[1]; index++) {
            size = Math.addExact(size, serializedSizes[index]);
        }
        byte[] encoded = new byte[size];
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.wrappedBuffer(encoded).clear());
        for (int index = range[0]; index < range[1]; index++) {
            sections[index].write(buffer);
        }
        if (buffer.writerIndex() != encoded.length) {
            throw new IllegalStateException(
                "Chunk section range expected " + encoded.length
                    + " bytes but wrote " + buffer.writerIndex()
            );
        }
        return encoded;
    }

    private static List<int[]> partition(final int[] sizes, final int totalBytes, final int taskCount) {
        if (taskCount < 1 || taskCount > sizes.length) {
            throw new IllegalArgumentException("Task count must fit the section count");
        }
        List<int[]> ranges = new ArrayList<>(taskCount);
        int from = 0;
        int remainingBytes = totalBytes;
        for (int task = 0; task < taskCount; task++) {
            int remainingTasks = taskCount - task;
            int maximumEnd = sizes.length - (remainingTasks - 1);
            int targetBytes = Math.ceilDiv(remainingBytes, remainingTasks);
            int end = from;
            int rangeBytes = 0;
            do {
                rangeBytes = Math.addExact(rangeBytes, sizes[end]);
                end++;
            } while (end < maximumEnd && rangeBytes < targetBytes);
            ranges.add(new int[] {from, end});
            from = end;
            remainingBytes -= rangeBytes;
        }
        return List.copyOf(ranges);
    }

    private static int[] serializedSizes(final LevelChunkSection[] sections) {
        int[] sizes = new int[sections.length];
        for (int index = 0; index < sections.length; index++) {
            sizes[index] = sections[index].getSerializedSize();
            if (sizes[index] < 0) {
                throw new IllegalStateException("Chunk section reported a negative serialised size");
            }
        }
        return sizes;
    }

    private static int totalBytes(final int[] sizes) {
        int total = 0;
        for (int size : sizes) {
            total = Math.addExact(total, size);
        }
        return total;
    }

    private static void requireTargetFilled(final FriendlyByteBuf target) {
        if (target.writerIndex() != target.capacity()) {
            throw new IllegalStateException(
                "Chunk packet buffer expected " + target.capacity()
                    + " bytes but wrote " + target.writerIndex()
            );
        }
    }
}
