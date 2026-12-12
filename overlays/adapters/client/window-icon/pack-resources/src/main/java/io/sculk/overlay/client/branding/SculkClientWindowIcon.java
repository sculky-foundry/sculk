package io.sculk.overlay.client.branding;

import com.mojang.blaze3d.platform.IconSet;
import com.mojang.blaze3d.platform.Window;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Set;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.metadata.MetadataSectionType;
import net.minecraft.server.packs.resources.IoSupplier;

/** Exact PackResources window-icon adapter selected by adapter.json. */
public final class SculkClientWindowIcon {
    private static final String ICON_RESOURCE_ROOT = "/META-INF/sculk/client-icons/";

    private SculkClientWindowIcon() {
    }

    public static void setIcon(
        final Window window,
        final PackResources vanillaResources,
        final IconSet ignoredVanillaIconSet
    ) throws IOException {
        window.setIcon(new IconPackResources(vanillaResources), IconSet.RELEASE);
    }

    private static final class IconPackResources implements PackResources {
        private final PackResources delegate;

        private IconPackResources(final PackResources delegate) {
            this.delegate = delegate;
        }

        @Override
        public IoSupplier<InputStream> getRootResource(final String... elements) {
            if (elements.length == 2 && "icons".equals(elements[0]) && isSculkIcon(elements[1])) {
                return iconSupplier(elements[1]);
            }
            return this.delegate.getRootResource(elements);
        }

        @Override
        public IoSupplier<InputStream> getResource(final PackType type, final Identifier location) {
            return this.delegate.getResource(type, location);
        }

        @Override
        public void listResources(
            final PackType type,
            final String namespace,
            final String path,
            final ResourceOutput output
        ) {
            this.delegate.listResources(type, namespace, path, output);
        }

        @Override
        public Set<String> getNamespaces(final PackType type) {
            return this.delegate.getNamespaces(type);
        }

        @Override
        public <T> T getMetadataSection(final MetadataSectionType<T> type) throws IOException {
            return this.delegate.getMetadataSection(type);
        }

        @Override
        public PackLocationInfo location() {
            return this.delegate.location();
        }

        @Override
        public void close() {
        }
    }

    private static boolean isSculkIcon(final String fileName) {
        return switch (fileName) {
            case "icon_16x16.png", "icon_32x32.png", "icon_48x48.png",
                "icon_128x128.png", "icon_256x256.png" -> true;
            default -> false;
        };
    }

    private static IoSupplier<InputStream> iconSupplier(final String fileName) {
        return () -> {
            InputStream stream = SculkClientWindowIcon.class.getResourceAsStream(ICON_RESOURCE_ROOT + fileName);
            if (stream == null) {
                throw new FileNotFoundException(ICON_RESOURCE_ROOT + fileName);
            }
            return stream;
        };
    }
}
