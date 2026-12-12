package io.sculk.patcher.patch;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class DeterministicPackager {
    public void write(final Path outputJar, final Map<String, ArchiveEntryContent> entries) throws IOException {
        Objects.requireNonNull(outputJar, "outputJar");
        Objects.requireNonNull(entries, "entries");
        try (
            OutputStream fileOutput = Files.newOutputStream(outputJar);
            ZipOutputStream jarOutput = new ZipOutputStream(fileOutput)
        ) {
            for (Map.Entry<String, ArchiveEntryContent> entry : entries.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .toList()) {
                ZipEntry outputEntry = new ZipEntry(entry.getKey());
                outputEntry.setTime(0L);
                jarOutput.putNextEntry(outputEntry);
                if (!entry.getValue().directory()) {
                    entry.getValue().source().copyTo(jarOutput);
                }
                jarOutput.closeEntry();
            }
        }
    }
}
