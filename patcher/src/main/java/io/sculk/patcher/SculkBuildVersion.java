package io.sculk.patcher;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

public final class SculkBuildVersion {
    private static final String RESOURCE = "META-INF/sculk/build.properties";
    private static final String CURRENT = load();

    private SculkBuildVersion() {
    }

    public static String current() {
        return CURRENT;
    }

    private static String load() {
        Properties properties = new Properties();
        ClassLoader loader = SculkBuildVersion.class.getClassLoader();
        try (InputStream input = loader.getResourceAsStream(RESOURCE)) {
            if (input == null) {
                throw new PatcherException("Missing generated Sculk build version resource: " + RESOURCE);
            }
            properties.load(input);
        } catch (IOException exception) {
            throw new PatcherException("Failed to load generated Sculk build version resource", exception);
        }

        String version = properties.getProperty("sculkVersion");
        if (version == null || version.isBlank()) {
            throw new PatcherException("Generated Sculk build version is missing sculkVersion");
        }
        return version;
    }
}
