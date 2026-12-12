package io.sculk.overlay.client.chunk;

import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

/** Exact adapter for previews where the chunk cache consumes the complete packet payload. */
public final class SculkClientChunkCacheAccess {
    private SculkClientChunkCacheAccess() {
    }

    public static LevelChunk replaceLegacy(
        final ClientChunkCache cache,
        final int chunkX,
        final int chunkZ,
        final FriendlyByteBuf buffer,
        final Map<Heightmap.Types, long[]> heightmaps,
        final Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> blockEntities
    ) {
        throw new UnsupportedOperationException("Split-buffer chunk cache ABI is unavailable");
    }

    public static LevelChunk replacePacketData(
        final ClientChunkCache cache,
        final int chunkX,
        final int chunkZ,
        final ClientboundLevelChunkPacketData data
    ) {
        return cache.replaceWithPacketData(chunkX, chunkZ, data);
    }
}
