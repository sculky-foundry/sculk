package io.sculk.overlay.logicalserver.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Tag("unit")
@Timeout(value = 10, unit = TimeUnit.SECONDS)
final class SculkPlayerChunkSendPipelineJUnitTest {
    @Test
    void filtersUnresolvedChunksBeforeApplyingVanillaQuotaOrdering() {
        ChunkPos unresolvedNearest = new ChunkPos(0, 0);
        ChunkPos loadedFar = new ChunkPos(5, 0);
        ChunkPos loadedNearest = new ChunkPos(1, 0);
        ChunkPos loadedSecond = new ChunkPos(2, 0);
        TrackingLongSet pending = new TrackingLongSet(List.of(
            unresolvedNearest.pack(),
            loadedFar.pack(),
            loadedNearest.pack(),
            loadedSecond.pack()
        ));
        Map<Long, LevelChunk> loaded = new LinkedHashMap<>();
        loaded.put(loadedFar.pack(), new LevelChunk(loadedFar));
        loaded.put(loadedNearest.pack(), new LevelChunk(loadedNearest));
        loaded.put(loadedSecond.pack(), new LevelChunk(loadedSecond));
        ChunkMap chunkMap = new ChunkMap(loaded, Thread.currentThread());
        SculkLogicalServerParallelRuntimeManager manager =
            new SculkLogicalServerParallelRuntimeManager("adapter-test");
        manager.startSession("26.2");
        try {
            List<LevelChunk> selected = SculkPlayerChunkSendPipeline.collectChunksToSend(
                pending,
                false,
                2.75F,
                chunkMap,
                new ChunkPos(0, 0)
            );

            assertEquals(List.of(loadedNearest, loadedSecond), positions(selected));
            assertEquals(4, chunkMap.lookups());
            assertEquals(Set.of(loadedNearest.pack(), loadedSecond.pack()), pending.removed());
            assertEquals(
                List.of(unresolvedNearest.pack(), loadedFar.pack()),
                pending.remaining()
            );
        } finally {
            manager.stopSession();
        }
    }

    @Test
    void memoryConnectionObeysTheFeedbackControlledBatchQuota() {
        ChunkPos nearest = new ChunkPos(1, 0);
        ChunkPos second = new ChunkPos(2, 0);
        ChunkPos third = new ChunkPos(3, 0);
        TrackingLongSet pending = new TrackingLongSet(List.of(
            third.pack(),
            second.pack(),
            nearest.pack()
        ));
        Map<Long, LevelChunk> loaded = new LinkedHashMap<>();
        loaded.put(nearest.pack(), new LevelChunk(nearest));
        loaded.put(second.pack(), new LevelChunk(second));
        loaded.put(third.pack(), new LevelChunk(third));
        ChunkMap chunkMap = new ChunkMap(loaded, Thread.currentThread());
        SculkLogicalServerParallelRuntimeManager manager =
            new SculkLogicalServerParallelRuntimeManager("memory-connection-quota-test");
        manager.startSession("26.2");
        try {
            List<LevelChunk> selected = SculkPlayerChunkSendPipeline.collectChunksToSend(
                pending,
                true,
                1.75F,
                chunkMap,
                new ChunkPos(0, 0)
            );

            assertEquals(List.of(nearest), positions(selected));
            assertEquals(Set.of(nearest.pack()), pending.removed());
            assertEquals(List.of(third.pack(), second.pack()), pending.remaining());
        } finally {
            manager.stopSession();
        }
    }

    private static List<ChunkPos> positions(final List<LevelChunk> chunks) {
        return chunks.stream().map(LevelChunk::getPos).toList();
    }

    private static final class TrackingLongSet implements LongSet {
        private final LinkedHashSet<Long> values;
        private final LinkedHashSet<Long> removed = new LinkedHashSet<>();

        private TrackingLongSet(final List<Long> values) {
            this.values = new LinkedHashSet<>(values);
        }

        @Override
        public long[] toLongArray() {
            long[] result = new long[this.values.size()];
            int index = 0;
            for (long value : this.values) {
                result[index++] = value;
            }
            return result;
        }

        @Override
        public boolean remove(final long value) {
            boolean changed = this.values.remove(value);
            if (changed) {
                this.removed.add(value);
            }
            return changed;
        }

        private Set<Long> removed() {
            return Set.copyOf(this.removed);
        }

        private List<Long> remaining() {
            return new ArrayList<>(this.values);
        }
    }
}
