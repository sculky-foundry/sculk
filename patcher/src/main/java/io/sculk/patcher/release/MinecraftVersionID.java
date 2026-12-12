package io.sculk.patcher.release;

import io.sculk.patcher.PatcherException;
import java.util.ArrayList;
import java.util.List;

public record MinecraftVersionID(String value, List<Integer> parts) implements Comparable<MinecraftVersionID> {
    public MinecraftVersionID {
        if (value == null || value.isBlank()) {
            throw new PatcherException("Minecraft version id must not be blank");
        }
        parts = List.copyOf(parts);
        if (parts.isEmpty()) {
            throw new PatcherException("Minecraft version id has no numeric parts: " + value);
        }
    }

    public static MinecraftVersionID parse(final String value) {
        String[] tokens = value.split("\\.");
        List<Integer> parts = new ArrayList<>();
        for (String token : tokens) {
            if (token.isBlank()) {
                throw new PatcherException("Invalid Minecraft version id: " + value);
            }

            try {
                parts.add(Integer.parseInt(token));
            } catch (NumberFormatException exception) {
                throw new PatcherException("Unsupported non-release Minecraft version id: " + value, exception);
            }
        }

        return new MinecraftVersionID(value, parts);
    }

    @Override
    public int compareTo(final MinecraftVersionID other) {
        int max = Math.max(this.parts.size(), other.parts.size());
        for (int i = 0; i < max; i++) {
            int left = i < this.parts.size() ? this.parts.get(i) : 0;
            int right = i < other.parts.size() ? other.parts.get(i) : 0;
            int comparison = Integer.compare(left, right);
            if (comparison != 0) {
                return comparison;
            }
        }

        return this.value.compareTo(other.value);
    }
}
