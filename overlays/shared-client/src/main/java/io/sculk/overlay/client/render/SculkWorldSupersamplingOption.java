package io.sculk.overlay.client.render;

import io.sculk.overlay.client.diagnostics.SculkClientDiagnostics;
import io.sculk.overlay.client.runtime.SculkClientRuntimeBootstrap;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Properties;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.OptionsList;
import net.minecraft.network.chat.Component;

public final class SculkWorldSupersamplingOption {
    private static final String PROPERTY = "worldSupersamplingPercent";
    private static final String LEGACY_PROPERTY = "worldSupersampling2x";
    private static final String FILE_NAME = "sculk-options.properties";
    private static final int[] PERCENTAGES = {0, 125, 150, 200, 300, 400};
    private static final OptionInstance<Integer> OPTION = new OptionInstance<>(
        "Supersampling",
        OptionInstance.cachedConstantTooltip(Component.translatable("sculk.options.supersampling.tooltip")),
        (caption, index) -> Options.genericValueLabel(
            caption,
            Component.literal(index == 0 ? "Disabled" : PERCENTAGES[index] + "%")
        ),
        new OptionInstance.IntRange(0, PERCENTAGES.length - 1),
        0,
        index -> save(PERCENTAGES[index])
    );

    static {
        OPTION.set(load());
    }

    private SculkWorldSupersamplingOption() {
    }

    public static boolean enabled() {
        return scalePercent() > 0;
    }

    public static int scalePercent() {
        if (!available()) {
            return 0;
        }
        return PERCENTAGES[OPTION.get()];
    }

    public static void addQualityWithSupersampling(
        final OptionsList optionsList,
        final OptionInstance<?>[] vanillaOptions
    ) {
        if (!available()) {
            optionsList.addSmall(vanillaOptions);
            return;
        }
        OptionInstance<?>[] qualityOptions = Arrays.copyOf(vanillaOptions, vanillaOptions.length + 1);
        qualityOptions[vanillaOptions.length] = OPTION;
        optionsList.addSmall(qualityOptions);
    }

    private static boolean available() {
        return SculkClientRuntimeBootstrap.context().renderCapabilities()
            .permits(SculkRenderFeature.WORLD_SUPERSAMPLING);
    }

    private static int load() {
        Path path = optionPath();
        if (!Files.isRegularFile(path)) {
            return 0;
        }
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(path)) {
            properties.load(input);
            String percentage = properties.getProperty(PROPERTY);
            if (percentage != null) {
                try {
                    return indexOfPercentage(Integer.parseInt(percentage));
                } catch (NumberFormatException ignored) {
                }
            }
            return Boolean.parseBoolean(properties.getProperty(LEGACY_PROPERTY, "false"))
                ? indexOfPercentage(200)
                : 0;
        } catch (IOException exception) {
            SculkClientDiagnostics.warningRateLimited(
                "WORLD_SUPERSAMPLING_OPTION_READ_FAILED",
                "world-supersampling",
                SculkClientRuntimeBootstrap.context().minecraftVersion(),
                "client",
                "options",
                "Could not read world supersampling option; using disabled",
                exception,
                "path",
                path.toString()
            );
            return 0;
        }
    }

    private static int indexOfPercentage(final int percentage) {
        for (int index = 0; index < PERCENTAGES.length; ++index) {
            if (PERCENTAGES[index] == percentage) {
                return index;
            }
        }
        return 0;
    }

    private static void save(final Integer percentage) {
        Path target = optionPath();
        Path temporary = null;
        try {
            temporary = Files.createTempFile(target.getParent(), "sculk-options-", ".tmp");
            Properties properties = new Properties();
            properties.setProperty(PROPERTY, Integer.toString(percentage));
            try (OutputStream output = Files.newOutputStream(temporary)) {
                properties.store(output, "Sculk client options");
            }
            try {
                Files.move(
                    temporary,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                );
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            temporary = null;
        } catch (IOException exception) {
            SculkClientDiagnostics.errorRateLimited(
                "WORLD_SUPERSAMPLING_OPTION_WRITE_FAILED",
                "world-supersampling",
                SculkClientRuntimeBootstrap.context().minecraftVersion(),
                "client",
                "options",
                "Could not save world supersampling option",
                exception,
                "path",
                target.toString()
            );
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static Path optionPath() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve(FILE_NAME);
    }
}
