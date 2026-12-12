package io.sculk.patcher.assets;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

public record ICOIconInfo(
    Path path,
    List<Entry> entries
) {
    public ICOIconInfo {
        entries = List.copyOf(entries);
    }

    public boolean containsSize(final int size) {
        return this.entries.stream().anyMatch(entry -> entry.width() == size && entry.height() == size);
    }

    public String dimensions() {
        return this.entries.stream()
            .map(entry -> entry.width() + "x" + entry.height() + "/" + entry.bitCount())
            .collect(Collectors.joining(","));
    }

    public record Entry(
        int width,
        int height,
        int bitCount,
        long bytes,
        long offset
    ) {
    }
}
