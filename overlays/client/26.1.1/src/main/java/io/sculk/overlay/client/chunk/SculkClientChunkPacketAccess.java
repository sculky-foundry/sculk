package io.sculk.overlay.client.chunk;

import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;

public final class SculkClientChunkPacketAccess {
    private SculkClientChunkPacketAccess() {
    }

    public static ClientboundLevelChunkPacketData chunkData(
        final ClientboundLevelChunkWithLightPacket packet
    ) {
        return packet.getChunkData();
    }
}
