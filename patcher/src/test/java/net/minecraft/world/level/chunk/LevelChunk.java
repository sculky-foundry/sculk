package net.minecraft.world.level.chunk;

import net.minecraft.world.level.ChunkPos;

public final class LevelChunk {
    private final ChunkPos position;
    private final LevelChunkSection[] sections;

    public LevelChunk(final ChunkPos position) {
        this(position, new LevelChunkSection[0]);
    }

    public LevelChunk(final ChunkPos position, final LevelChunkSection[] sections) {
        this.position = position;
        this.sections = sections;
    }

    public ChunkPos getPos() {
        return this.position;
    }

    public LevelChunkSection[] getSections() {
        return this.sections;
    }
}
