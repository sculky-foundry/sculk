package net.minecraft.server.level;

import java.util.Map;
import net.minecraft.world.level.chunk.LevelChunk;

public final class ChunkMap {
    private final Map<Long, LevelChunk> loadedChunks;
    private final Thread ownerThread;
    private int lookups;

    public ChunkMap(final Map<Long, LevelChunk> loadedChunks, final Thread ownerThread) {
        this.loadedChunks = Map.copyOf(loadedChunks);
        this.ownerThread = ownerThread;
    }

    public LevelChunk getChunkToSend(final long packedPosition) {
        if (Thread.currentThread() != this.ownerThread) {
            throw new IllegalStateException("Live chunk lookup escaped the owner thread");
        }
        this.lookups++;
        return this.loadedChunks.get(packedPosition);
    }

    public int lookups() {
        return this.lookups;
    }
}
