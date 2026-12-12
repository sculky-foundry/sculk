package net.minecraft.world.level;

public record ChunkPos(int x, int z) {
    public long pack() {
        return (this.x & 0xFFFFFFFFL) | ((this.z & 0xFFFFFFFFL) << 32);
    }
}
