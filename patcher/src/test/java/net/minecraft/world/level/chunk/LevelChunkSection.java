package net.minecraft.world.level.chunk;

import java.util.Arrays;
import net.minecraft.network.FriendlyByteBuf;

public final class LevelChunkSection {
    private final byte[] serialized;

    public LevelChunkSection(final byte[] serialized) {
        this.serialized = serialized.clone();
    }

    public LevelChunkSection copy() {
        return new LevelChunkSection(this.serialized);
    }

    public int getSerializedSize() {
        return this.serialized.length;
    }

    public void write(final FriendlyByteBuf target) {
        target.writeBytes(this.serialized);
    }

    public byte[] serialized() {
        return Arrays.copyOf(this.serialized, this.serialized.length);
    }
}
