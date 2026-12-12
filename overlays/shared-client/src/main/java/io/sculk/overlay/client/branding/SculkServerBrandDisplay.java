package io.sculk.overlay.client.branding;

import net.minecraft.client.multiplayer.ClientPacketListener;

public final class SculkServerBrandDisplay {
    private static final String VANILLA_PROTOCOL_BRAND = "vanilla";
    private static final String VANILLA_DISPLAY_BRAND = "Vanilla";

    private SculkServerBrandDisplay() {
    }

    public static String displayName(final ClientPacketListener connection) {
        String brand = connection.serverBrand();
        return VANILLA_PROTOCOL_BRAND.equals(brand) ? VANILLA_DISPLAY_BRAND : brand;
    }
}
