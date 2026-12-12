package io.sculk.overlay.logicalserver.runtime;

import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.util.Mth;

public final class SculkPlayerChunkSendPipeline {
    private SculkPlayerChunkSendPipeline() {
    }

    public static List<LevelChunk> collectChunksToSend(
        final LongSet pendingChunks,
        final boolean memoryConnection,
        final float batchQuota,
        final ChunkMap chunkMap,
        final ChunkPos center
    ) {
        SculkLogicalServerParallelRuntime runtime =
            SculkLogicalServerParallelRuntimeManager.activeRuntimeForCurrentThread();
        if (runtime == null) {
            throw new IllegalStateException(
                "Sculk logical-server chunk-send preparation requires an active owner-thread runtime"
            );
        }

        long[] pendingSnapshot = pendingChunks.toLongArray();
        long[] loadedPositions = new long[pendingSnapshot.length];
        LevelChunk[] loadedChunks = new LevelChunk[pendingSnapshot.length];
        int loadedCount = 0;
        for (long position : pendingSnapshot) {
            LevelChunk chunk = chunkMap.getChunkToSend(position);
            if (chunk != null) {
                loadedPositions[loadedCount] = chunk.getPos().pack();
                loadedChunks[loadedCount] = chunk;
                loadedCount++;
            }
        }
        if (loadedCount != loadedPositions.length) {
            loadedPositions = Arrays.copyOf(loadedPositions, loadedCount);
            loadedChunks = Arrays.copyOf(loadedChunks, loadedCount);
        }

        int quota = Math.max(0, Mth.floor(batchQuota));
        int limit = loadedCount <= quota ? loadedCount : quota;
        int[] selectedIndices = SculkLogicalServerChunkPriority.selectNearestIndices(
            loadedPositions,
            center.x(),
            center.z(),
            limit,
            runtime
        );

        List<LevelChunk> selectedChunks = new ArrayList<>(selectedIndices.length);
        for (int selectedIndex : selectedIndices) {
            selectedChunks.add(loadedChunks[selectedIndex]);
        }
        for (LevelChunk chunk : selectedChunks) {
            pendingChunks.remove(chunk.getPos().pack());
        }
        return List.copyOf(selectedChunks);
    }
}
