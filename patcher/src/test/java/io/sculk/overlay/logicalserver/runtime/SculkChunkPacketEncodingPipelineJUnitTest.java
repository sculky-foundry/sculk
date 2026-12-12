package io.sculk.overlay.logicalserver.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.concurrent.TimeUnit;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@Tag("unit")
@Timeout(value = 10, unit = TimeUnit.SECONDS)
final class SculkChunkPacketEncodingPipelineJUnitTest {
    @Test
    void smallPacketUsesVanillaOrderWithoutWorkerDispatch() {
        byte[][] payloads = {payload(17, 1), payload(31, 2), payload(7, 3)};
        LevelChunk chunk = chunk(payloads);
        ByteBuf output = Unpooled.wrappedBuffer(new byte[totalLength(payloads)]).clear();
        SculkLogicalServerParallelRuntimeManager manager =
            new SculkLogicalServerParallelRuntimeManager("packet-small");
        SculkLogicalServerParallelRuntime runtime = manager.startSession("26.2");
        try {
            SculkChunkPacketEncodingPipeline.extractChunkData(
                new FriendlyByteBuf(output),
                chunk
            );

            assertArrayEquals(concatenate(payloads), output.array());
            assertEquals(0L, runtime.detachedBatchCount());
            assertEquals(0L, runtime.chunkPacketSerialEncodeCount());
            assertEquals(0L, runtime.chunkPacketParallelEncodeCount());
        } finally {
            manager.stopSession();
        }
    }

    @ParameterizedTest(name = "{0} workers: identical bytes with {1} parallel probes")
    @CsvSource({"1, 0", "2, 1"})
    void largePacketUsesParallelProbesOnlyWithEnoughWorkers(
        final int workers,
        final int expectedProbes
    ) {
        byte[][] payloads = new byte[8][];
        for (int index = 0; index < payloads.length; index++) {
            payloads[index] = payload(16 * 1024, index + 1);
        }
        byte[] expected = concatenate(payloads);
        try (var runtime = new SculkLogicalServerParallelRuntime(
            "packet-probe", "26.2", Thread.currentThread(), workers, 8, TimeUnit.MILLISECONDS.toNanos(2)
        )) {
            for (int attempt = 0; attempt < 2; attempt++) {
                ByteBuf output = Unpooled.wrappedBuffer(new byte[expected.length]).clear();
                SculkChunkPacketEncodingPipeline.encodeChunkData(
                    new FriendlyByteBuf(output),
                    chunk(payloads),
                    runtime
                );
                assertArrayEquals(expected, output.array());
                assertEquals(0, runtime.inFlightTaskCount());
                assertEquals(expectedProbes, runtime.chunkPacketSerialEncodeCount());
                assertEquals(attempt * expectedProbes, runtime.chunkPacketParallelEncodeCount());
                assertEquals(attempt * expectedProbes, runtime.detachedBatchCount());
            }
        }
    }

    @Test
    void workerCountDoesNotWrapAtTheUpperPayloadBoundary() {
        assertEquals(8, SculkChunkPacketEncodingPipeline.workerTaskCount(8, 24, Integer.MAX_VALUE));
        assertEquals(3, SculkChunkPacketEncodingPipeline.workerTaskCount(8, 24, 65_537));
    }

    @Test
    void workerAndHeapPoliciesBoundTransientParallelWork() {
        assertEquals(1, SculkChunkPacketEncodingPipeline.workerTaskCount(8, 24, 65_535));
        assertEquals(2, SculkChunkPacketEncodingPipeline.workerTaskCount(8, 24, 65_536));
        assertEquals(4, SculkChunkPacketEncodingPipeline.workerTaskCount(4, 24, 512 * 1024));
        assertEquals(
            8L * SculkChunkPacketEncodingPipeline.MEBIBYTE,
            SculkChunkPacketEncodingPipeline.transientReservationBytes(64 * 1024)
        );
        assertFalse(SculkChunkPacketEncodingPipeline.hasHeapHeadroom(
            2L * 1024L * 1024L * 1024L,
            2L * 1024L * 1024L * 1024L,
            128L * 1024L * 1024L,
            8L * 1024L * 1024L
        ));
        assertTrue(SculkChunkPacketEncodingPipeline.hasHeapHeadroom(
            2L * 1024L * 1024L * 1024L,
            1024L * 1024L * 1024L,
            512L * 1024L * 1024L,
            8L * 1024L * 1024L
        ));
    }

    private static LevelChunk chunk(final byte[][] payloads) {
        LevelChunkSection[] sections = new LevelChunkSection[payloads.length];
        for (int index = 0; index < payloads.length; index++) {
            sections[index] = new LevelChunkSection(payloads[index]);
        }
        return new LevelChunk(new ChunkPos(4, -7), sections);
    }

    private static byte[] payload(final int length, final int seed) {
        byte[] result = new byte[length];
        for (int index = 0; index < result.length; index++) {
            result[index] = (byte) (seed * 31 + index);
        }
        return result;
    }

    private static int totalLength(final byte[][] payloads) {
        int total = 0;
        for (byte[] payload : payloads) {
            total += payload.length;
        }
        return total;
    }

    private static byte[] concatenate(final byte[][] payloads) {
        byte[] result = new byte[totalLength(payloads)];
        int offset = 0;
        for (byte[] payload : payloads) {
            System.arraycopy(payload, 0, result, offset, payload.length);
            offset += payload.length;
        }
        return result;
    }
}
