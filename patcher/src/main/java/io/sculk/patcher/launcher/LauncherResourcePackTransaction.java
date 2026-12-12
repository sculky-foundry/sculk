package io.sculk.patcher.launcher;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.json.JSONWriter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

final class LauncherResourcePackTransaction {
    static final String RUNTIME_ENTRY = "META-INF/sculk/client-resource-pack.zip";
    static final String PACK_FILE_NAME = "Sculk.zip";
    static final String PACK_ID = "file/Sculk.zip";

    private static final long MAX_PACK_BYTES = 64L * 1024L * 1024L;
    private static final int MAX_PACK_ENTRIES = 4096;
    private static final String PACK_MARKER_ID = "sculk-menu-theme";
    private static final String PACK_DESCRIPTION = "Looks like Sculk spreads across your interfaces!";

    private final WorkspacePathValidator pathValidator;
    private final LauncherTransactionStore transactionStore;
    private final Path minecraftDirectory;
    private final Path transactionRoot;
    private final Path resourceRoot;
    private final Path targetPack;
    private final Path options;
    private final Path stagedPack;
    private final Path stagedOptions;
    private final Path sourcePack;
    private final Path sourceOptions;
    private final Path metadata;
    private final byte[] newPack;
    private final byte[] newOptions;
    private final Snapshot packSnapshot;
    private final Snapshot optionsSnapshot;
    private final boolean configureOptions;
    private boolean packPublicationAttempted;
    private boolean optionsPublicationAttempted;

    private LauncherResourcePackTransaction(
        final WorkspacePathValidator pathValidator,
        final Path minecraftDirectory,
        final Path transactionRoot,
        final byte[] newPack,
        final byte[] newOptions,
        final Snapshot packSnapshot,
        final Snapshot optionsSnapshot,
        final boolean configureOptions
    ) {
        this.pathValidator = pathValidator;
        this.transactionStore = new LauncherTransactionStore(pathValidator);
        this.minecraftDirectory = minecraftDirectory;
        this.transactionRoot = transactionRoot;
        this.resourceRoot = pathValidator.resolveInside(transactionRoot, Path.of("resource-pack"));
        this.targetPack = pathValidator.resolveInside(
            minecraftDirectory,
            Path.of("resourcepacks", PACK_FILE_NAME)
        );
        this.options = pathValidator.resolveInside(minecraftDirectory, Path.of("options.txt"));
        this.stagedPack = pathValidator.resolveInside(this.resourceRoot, Path.of("staged-Sculk.zip"));
        this.stagedOptions = pathValidator.resolveInside(this.resourceRoot, Path.of("staged-options.txt"));
        this.sourcePack = pathValidator.resolveInside(this.resourceRoot, Path.of("source-Sculk.zip"));
        this.sourceOptions = pathValidator.resolveInside(this.resourceRoot, Path.of("source-options.txt"));
        this.metadata = pathValidator.resolveInside(this.resourceRoot, Path.of("metadata.json"));
        this.newPack = newPack.clone();
        this.newOptions = newOptions.clone();
        this.packSnapshot = packSnapshot;
        this.optionsSnapshot = optionsSnapshot;
        this.configureOptions = configureOptions;
    }

    static Optional<LauncherResourcePackTransaction> prepare(
        final WorkspacePathValidator pathValidator,
        final Path minecraftDirectory,
        final Path sourceClientJar,
        final Path transactionRoot,
        final boolean configureOptions
    ) throws IOException {
        Optional<EmbeddedPack> embedded = embeddedPack(sourceClientJar);
        if (embedded.isEmpty()) {
            return Optional.empty();
        }
        EmbeddedPack source = embedded.orElseThrow();
        byte[] newPack = source.bytes();
        validatePack(newPack, true, Optional.of(source.format()));

        Path targetPack = pathValidator.resolveInside(
            minecraftDirectory,
            Path.of("resourcepacks", PACK_FILE_NAME)
        );
        Snapshot packSnapshot = snapshot(targetPack);
        if (packSnapshot.exists()) {
            validatePack(packSnapshot.bytes(), true, Optional.empty());
            newPack = preserveCompatibleRange(newPack, packSnapshot.bytes());
            validatePack(newPack, true, Optional.of(source.format()));
        }

        Path options = pathValidator.resolveInside(minecraftDirectory, Path.of("options.txt"));
        Snapshot optionsSnapshot = snapshot(options);
        byte[] updatedOptions = configureOptions
            ? selectedOptions(optionsSnapshot.bytes(), optionsSnapshot.exists())
            : new byte[0];
        LauncherResourcePackTransaction transaction = new LauncherResourcePackTransaction(
            pathValidator,
            minecraftDirectory,
            transactionRoot,
            newPack,
            updatedOptions,
            packSnapshot,
            optionsSnapshot,
            configureOptions
        );
        transaction.stage();
        return Optional.of(transaction);
    }

    void publish() throws IOException {
        this.requireUnchanged();
        Files.createDirectories(this.targetPack.getParent());
        this.packPublicationAttempted = true;
        this.writeMetadata("PUBLISHING_PACK");
        publishBytes(this.stagedPack, this.targetPack, this.packSnapshot);
        if (this.configureOptions) {
            this.optionsPublicationAttempted = true;
            this.writeMetadata("PUBLISHING_OPTIONS");
            publishBytes(this.stagedOptions, this.options, this.optionsSnapshot);
        }
        this.writeMetadata("PUBLISHED");
        this.validatePublished();
    }

    void validatePublished() {
        requireHash(this.targetPack, sha256(this.newPack), "Sculk resource pack");
        if (this.configureOptions) {
            requireHash(this.options, sha256(this.newOptions), "Minecraft options");
        }
    }

    void rollback() {
        if (this.packPublicationAttempted) {
            restore(this.targetPack, this.packSnapshot, sha256(this.newPack), "Sculk resource pack");
        }
        if (this.optionsPublicationAttempted) {
            restore(this.options, this.optionsSnapshot, sha256(this.newOptions), "Minecraft options");
        }
    }

    void requireUnchanged() {
        this.requireUnchanged(this.targetPack, this.packSnapshot);
        if (this.configureOptions) {
            this.requireUnchanged(this.options, this.optionsSnapshot);
        }
    }

    private void requireUnchanged(final Path target, final Snapshot source) {
        this.pathValidator.revalidateForMutation(this.minecraftDirectory, target);
        try {
            Snapshot current = snapshot(target);
            if (current.exists() != source.exists() || !current.sha256().equals(source.sha256())) {
                throw new PatcherException("Installation source changed during preparation: " + target);
            }
        } catch (IOException exception) {
            throw new PatcherException("Cannot recheck installation source: " + target, exception);
        }
    }

    static void recover(
        final WorkspacePathValidator pathValidator,
        final Path minecraftDirectory,
        final Path transactionRoot,
        final boolean committed
    ) {
        Path resourceRoot = pathValidator.resolveInside(transactionRoot, Path.of("resource-pack"));
        Path metadata = pathValidator.resolveInside(resourceRoot, Path.of("metadata.json"));
        if (!Files.exists(resourceRoot)) {
            return;
        }
        if (!Files.isRegularFile(metadata)) {
            throw new PatcherException("Resource-pack transaction has no valid metadata");
        }
        try {
            JSONValue.JSONObject record = JSONParser.parse(Files.readString(metadata)).asObject();
            record.requireOnlyFields(Set.of(
                "schemaVersion", "state", "packSourceExists", "packSourceSha256",
                "optionsConfigured", "optionsSourceExists", "optionsSourceSha256",
                "newPackSha256", "newOptionsSha256", "packPublicationAttempted", "optionsPublicationAttempted"
            ), "$resourcePackTransaction");
            if (record.requiredLong("schemaVersion") != 1L) {
                throw new PatcherException("Unsupported resource-pack transaction schema");
            }
            Path targetPack = pathValidator.resolveInside(
                minecraftDirectory,
                Path.of("resourcepacks", PACK_FILE_NAME)
            );
            Path options = pathValidator.resolveInside(minecraftDirectory, Path.of("options.txt"));
            if (committed) {
                requireHash(targetPack, record.requiredString("newPackSha256"), "Sculk resource pack");
                if (record.required("optionsConfigured").asBoolean()) {
                    requireHash(options, record.requiredString("newOptionsSha256"), "Minecraft options");
                }
                return;
            }

            Snapshot packSource = recoverySnapshot(
                pathValidator,
                resourceRoot,
                "source-Sculk.zip",
                record.required("packSourceExists").asBoolean(),
                record.requiredString("packSourceSha256")
            );
            // Older transactions did not record attempts, so retain their conservative recovery contract.
            if (record.optional("packPublicationAttempted").map(JSONValue::asBoolean).orElse(true)) {
                restore(targetPack, packSource, record.requiredString("newPackSha256"), "Sculk resource pack");
            }
            if (record.required("optionsConfigured").asBoolean()
                && record.optional("optionsPublicationAttempted").map(JSONValue::asBoolean).orElse(true)) {
                Snapshot optionsSource = recoverySnapshot(
                    pathValidator,
                    resourceRoot,
                    "source-options.txt",
                    record.required("optionsSourceExists").asBoolean(),
                    record.requiredString("optionsSourceSha256")
                );
                restore(options, optionsSource, record.requiredString("newOptionsSha256"), "Minecraft options");
            }
        } catch (IOException | RuntimeException exception) {
            throw exception instanceof PatcherException patcherException
                ? patcherException
                : new PatcherException("Failed to recover Sculk resource-pack transaction", exception);
        }
    }

    private void stage() throws IOException {
        Files.createDirectories(this.resourceRoot);
        Files.write(this.stagedPack, this.newPack);
        if (this.packSnapshot.exists()) {
            Files.write(this.sourcePack, this.packSnapshot.bytes());
        }
        if (this.configureOptions) {
            Files.write(this.stagedOptions, this.newOptions);
            if (this.optionsSnapshot.exists()) {
                Files.write(this.sourceOptions, this.optionsSnapshot.bytes());
            }
        }
        this.writeMetadata("PREPARED");
    }

    private void writeMetadata(final String state) throws IOException {
        Map<String, JSONValue> values = new LinkedHashMap<>();
        values.put("schemaVersion", new JSONValue.JSONNumber("1"));
        values.put("state", new JSONValue.JSONString(state));
        values.put("packPublicationAttempted", new JSONValue.JSONBoolean(this.packPublicationAttempted));
        values.put("optionsPublicationAttempted", new JSONValue.JSONBoolean(this.optionsPublicationAttempted));
        values.put("packSourceExists", new JSONValue.JSONBoolean(this.packSnapshot.exists()));
        values.put("packSourceSha256", new JSONValue.JSONString(this.packSnapshot.sha256()));
        values.put("optionsConfigured", new JSONValue.JSONBoolean(this.configureOptions));
        values.put("optionsSourceExists", new JSONValue.JSONBoolean(this.optionsSnapshot.exists()));
        values.put("optionsSourceSha256", new JSONValue.JSONString(this.optionsSnapshot.sha256()));
        values.put("newPackSha256", new JSONValue.JSONString(sha256(this.newPack)));
        values.put(
            "newOptionsSha256",
            new JSONValue.JSONString(this.configureOptions ? sha256(this.newOptions) : "absent")
        );
        Files.writeString(
            this.metadata,
            JSONWriter.write(new JSONValue.JSONObject(values)),
            StandardCharsets.UTF_8
        );
    }

    private void publishBytes(final Path staged, final Path target, final Snapshot source) throws IOException {
        Path temporary = this.transactionStore.temporarySibling(target, UUID.randomUUID().toString());
        try {
            Files.copy(staged, temporary, StandardCopyOption.REPLACE_EXISTING);
            this.requireUnchanged(target, source);
            this.transactionStore.moveWithFallback(
                this.minecraftDirectory,
                temporary,
                target,
                true
            );
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Optional<EmbeddedPack> embeddedPack(final Path sourceClientJar) throws IOException {
        try (ZipFile runtime = new ZipFile(sourceClientJar.toFile())) {
            ZipEntry entry = runtime.getEntry(RUNTIME_ENTRY);
            if (entry == null) {
                return Optional.empty();
            }
            if (entry.isDirectory() || entry.getSize() <= 0L || entry.getSize() > MAX_PACK_BYTES) {
                throw new PatcherException("Embedded Sculk resource pack has an invalid size");
            }
            try (var input = runtime.getInputStream(entry)) {
                byte[] bytes = input.readNBytes(Math.toIntExact(MAX_PACK_BYTES + 1L));
                if (bytes.length > MAX_PACK_BYTES) {
                    throw new PatcherException("Embedded Sculk resource pack exceeds its size limit");
                }
                return Optional.of(new EmbeddedPack(bytes, runtimePackFormat(runtime)));
            }
        } catch (ZipException invalidSyntheticRuntime) {
            return Optional.empty();
        }
    }

    static byte[] preserveCompatibleRange(final byte[] incoming, final byte[] installed) throws IOException {
        Map<String, byte[]> next = packEntries(incoming);
        Map<String, byte[]> previous = packEntries(installed);
        if (!next.keySet().equals(previous.keySet()) || next.entrySet().stream()
            .anyMatch(entry -> !entry.getKey().equals("pack.mcmeta")
                && !Arrays.equals(entry.getValue(), previous.get(entry.getKey())))) {
            return incoming;
        }
        var nextRoot = JSONParser.parse(new String(next.get("pack.mcmeta"), StandardCharsets.UTF_8)).asObject();
        var previousRoot = JSONParser.parse(new String(previous.get("pack.mcmeta"), StandardCharsets.UTF_8)).asObject();
        var nextPack = nextRoot.requiredObject("pack");
        var previousPack = previousRoot.requiredObject("pack");
        if (previousPack.optional("min_format").isEmpty() || previousPack.optional("max_format").isEmpty()
            || !withoutFormatRange(nextRoot).equals(withoutFormatRange(previousRoot))) {
            return incoming;
        }
        PackFormat minimum = packFormat(nextPack.required("min_format"));
        PackFormat maximum = packFormat(nextPack.required("max_format"));
        PackFormat previousMinimum = packFormat(previousPack.required("min_format"));
        PackFormat previousMaximum = packFormat(previousPack.required("max_format"));
        if (previousMinimum.compareTo(previousMaximum) > 0) {
            throw new PatcherException("Installed Sculk resource pack has an invalid format range");
        }
        PackFormat mergedMinimum = minimum.compareTo(previousMinimum) <= 0 ? minimum : previousMinimum;
        PackFormat mergedMaximum = maximum.compareTo(previousMaximum) >= 0 ? maximum : previousMaximum;
        if (minimum.equals(mergedMinimum) && maximum.equals(mergedMaximum)) {
            return incoming;
        }
        // A shared launcher directory must keep stable and Preview declarations for byte-identical assets.
        return rewritePackMetadata(next, nextRoot, Map.of(
            "min_format", formatValue(mergedMinimum), "max_format", formatValue(mergedMaximum)));
    }

    static byte[] withExactMaximumFormat(final byte[] pack, final PackFormat format) throws IOException {
        var entries = packEntries(pack);
        var metadata = JSONParser.parse(new String(entries.get("pack.mcmeta"), StandardCharsets.UTF_8)).asObject();
        var declaration = metadata.requiredObject("pack");
        if (format.equals(packFormat(declaration.required("max_format")))) {
            return pack;
        }
        return rewritePackMetadata(entries, metadata, Map.of("max_format", formatValue(format)));
    }

    private static byte[] rewritePackMetadata(
        final Map<String, byte[]> entries,
        final JSONValue.JSONObject metadata,
        final Map<String, JSONValue> formats
    ) throws IOException {
        Map<String, JSONValue> packValues = new LinkedHashMap<>(metadata.requiredObject("pack").values());
        packValues.putAll(formats);
        Map<String, JSONValue> rootValues = new LinkedHashMap<>(metadata.values());
        rootValues.put("pack", new JSONValue.JSONObject(packValues));
        entries.put("pack.mcmeta", JSONWriter.write(new JSONValue.JSONObject(rootValues)).getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (String name : entries.keySet().stream().sorted().toList()) {
                ZipEntry entry = new ZipEntry(name);
                entry.setTime(0L);
                zip.putNextEntry(entry);
                zip.write(entries.get(name));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    static Map<String, byte[]> packEntries(final byte[] bytes) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!entry.isDirectory()) {
                    entries.put(entry.getName(), zip.readAllBytes());
                }
            }
        }
        return entries;
    }

    static JSONValue.JSONObject withoutFormatRange(final JSONValue.JSONObject metadata) {
        Map<String, JSONValue> pack = new LinkedHashMap<>(metadata.requiredObject("pack").values());
        pack.remove("min_format");
        pack.remove("max_format");
        Map<String, JSONValue> root = new LinkedHashMap<>(metadata.values());
        root.put("pack", new JSONValue.JSONObject(pack));
        return new JSONValue.JSONObject(root);
    }

    private static JSONValue formatValue(final PackFormat format) {
        return new JSONValue.JSONArray(List.of(
            new JSONValue.JSONNumber(Long.toString(format.major())),
            new JSONValue.JSONNumber(Long.toString(format.minor()))
        ));
    }

    static PackFormat runtimePackFormat(final ZipFile runtime) throws IOException {
        ZipEntry versionEntry = runtime.getEntry("version.json");
        if (versionEntry == null || versionEntry.isDirectory()) {
            throw new PatcherException("Client runtime has no exact version metadata for its resource pack");
        }
        try (var input = runtime.getInputStream(versionEntry)) {
            JSONValue.JSONObject packVersion = JSONParser.parse(
                new String(input.readAllBytes(), StandardCharsets.UTF_8)
            ).asObject().requiredObject("pack_version");
            return new PackFormat(
                packVersion.requiredLong("resource_major"),
                packVersion.requiredLong("resource_minor")
            );
        } catch (PatcherException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new PatcherException("Client runtime resource-pack version metadata is invalid", exception);
        }
    }

    static void validatePack(
        final byte[] bytes,
        final boolean requireOwnership,
        final Optional<PackFormat> expectedFormat
    ) {
        if (bytes.length == 0 || bytes.length > MAX_PACK_BYTES) {
            throw new PatcherException("Sculk resource pack has an invalid size");
        }
        Set<String> names = new HashSet<>();
        byte[] metadata = null;
        boolean icon = false;
        boolean vanillaGui = false;
        long expandedBytes = 0L;
        int entries = 0;
        try (ZipInputStream input = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                entries++;
                if (entries > MAX_PACK_ENTRIES) {
                    throw new PatcherException("Sculk resource pack has too many entries");
                }
                String name = entry.getName();
                if (name.isBlank() || name.contains("\\") || name.startsWith("/")
                    || name.contains("../") || !names.add(name)) {
                    throw new PatcherException("Sculk resource pack contains an unsafe or duplicate entry");
                }
                if (!"pack.mcmeta".equals(name)
                    && !"pack.png".equals(name)
                    && !name.startsWith("assets/minecraft/textures/gui/")) {
                    throw new PatcherException("Sculk resource pack contains a non-vanilla UI entry: " + name);
                }
                byte[] content = input.readNBytes(Math.toIntExact(MAX_PACK_BYTES - expandedBytes + 1L));
                expandedBytes += content.length;
                if (expandedBytes > MAX_PACK_BYTES) {
                    throw new PatcherException("Expanded Sculk resource pack exceeds its size limit");
                }
                if ("pack.mcmeta".equals(name)) {
                    metadata = content;
                } else if ("pack.png".equals(name)) {
                    icon = true;
                } else {
                    vanillaGui = true;
                }
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to validate Sculk resource pack", exception);
        }
        if (metadata == null || !icon || !vanillaGui) {
            throw new PatcherException("Sculk resource pack is missing required vanilla pack content");
        }
        try {
            JSONValue.JSONObject root = JSONParser.parse(
                new String(metadata, StandardCharsets.UTF_8)
            ).asObject();
            JSONValue.JSONObject pack = root.requiredObject("pack");
            JSONValue.JSONObject description = pack.requiredObject("description");
            if (expectedFormat.isPresent()) {
                PackFormat expected = expectedFormat.orElseThrow();
                PackFormat minimum = packFormat(pack.required("min_format"));
                PackFormat maximum = packFormat(pack.required("max_format"));
                if (minimum.compareTo(maximum) > 0
                    || expected.compareTo(minimum) < 0
                    || expected.compareTo(maximum) > 0) {
                    throw new PatcherException(
                        "Sculk resource pack range " + minimum.display() + "-" + maximum.display()
                            + " is incompatible with client runtime format " + expected.display()
                    );
                }
                if (!PACK_DESCRIPTION.equals(description.requiredString("text"))
                    || !"white".equals(description.requiredString("color"))) {
                    throw new PatcherException(
                        "Sculk resource pack description must use the exact white presentation"
                    );
                }
            }
            if (requireOwnership) {
                JSONValue.JSONObject marker = root.requiredObject("sculk");
                if (marker.requiredLong("schemaVersion") != 1L
                    || !PACK_MARKER_ID.equals(marker.requiredString("id"))) {
                    throw new PatcherException(
                        "Refusing to replace a resource pack without Sculk ownership"
                    );
                }
            }
        } catch (PatcherException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new PatcherException("Sculk resource pack metadata is invalid", exception);
        }
    }

    private static PackFormat packFormat(final JSONValue value) {
        if (value instanceof JSONValue.JSONNumber) {
            return new PackFormat(value.asLong(), 0L);
        }
        JSONValue.JSONArray format = value.asArray();
        if (format.values().size() != 2) {
            throw new PatcherException("Sculk resource pack format must contain major and minor values");
        }
        return new PackFormat(format.values().get(0).asLong(), format.values().get(1).asLong());
    }

    private static byte[] selectedOptions(final byte[] source, final boolean exists) {
        String text = exists ? new String(source, StandardCharsets.UTF_8) : "";
        String separator = text.contains("\r\n") ? "\r\n" : "\n";
        String[] lines = text.split("\\R", -1);
        List<String> updated = new ArrayList<>(List.of(lines));
        boolean found = false;
        boolean foundIncompatible = false;
        for (int index = 0; index < updated.size(); index++) {
            String line = updated.get(index);
            if (line.startsWith("incompatibleResourcePacks:")) {
                if (foundIncompatible) {
                    throw new PatcherException("Minecraft options contain duplicate incompatibleResourcePacks entries");
                }
                foundIncompatible = true;
                var incompatible = JSONParser.parse(line.substring("incompatibleResourcePacks:".length())).asArray();
                List<JSONValue> remaining = new ArrayList<>(incompatible.values());
                // Preview skips activation for one load when it clears a stale compatibility marker itself.
                // Removing only Sculk's previous consent also preserves vanilla rejection of incompatible packs.
                remaining.removeIf(value -> PACK_ID.equals(value.asString()));
                updated.set(index, "incompatibleResourcePacks:"
                    + JSONWriter.writeCompact(new JSONValue.JSONArray(remaining)));
                continue;
            }
            if (!line.startsWith("resourcePacks:")) {
                continue;
            }
            if (found) {
                throw new PatcherException("Minecraft options contain duplicate resourcePacks entries");
            }
            found = true;
            JSONValue.JSONArray packs = JSONParser.parse(line.substring("resourcePacks:".length())).asArray();
            List<JSONValue> values = new ArrayList<>(packs.values());
            values.removeIf(value -> PACK_ID.equals(value.asString()));
            values.add(new JSONValue.JSONString(PACK_ID));
            updated.set(
                index,
                "resourcePacks:" + JSONWriter.writeCompact(new JSONValue.JSONArray(values))
            );
        }
        if (!found) {
            List<JSONValue> packs = List.of(
                new JSONValue.JSONString("vanilla"),
                new JSONValue.JSONString(PACK_ID)
            );
            if (updated.size() == 1 && updated.getFirst().isEmpty()) {
                updated.clear();
            } else if (!updated.isEmpty() && updated.getLast().isEmpty()) {
                updated.removeLast();
            }
            updated.add("resourcePacks:" + JSONWriter.writeCompact(new JSONValue.JSONArray(packs)));
            updated.add("");
        }
        return String.join(separator, updated).getBytes(StandardCharsets.UTF_8);
    }

    private static Snapshot snapshot(final Path path) throws IOException {
        if (!Files.exists(path)) {
            return new Snapshot(false, new byte[0], "absent");
        }
        if (!Files.isRegularFile(path)) {
            throw new PatcherException("Expected a regular file: " + path);
        }
        byte[] bytes = Files.readAllBytes(path);
        return new Snapshot(true, bytes, sha256(bytes));
    }

    private static Snapshot recoverySnapshot(
        final WorkspacePathValidator pathValidator,
        final Path resourceRoot,
        final String fileName,
        final boolean exists,
        final String expectedSha256
    ) throws IOException {
        if (!exists) {
            if (!"absent".equals(expectedSha256)) {
                throw new PatcherException("Absent resource-pack snapshot has an invalid hash marker");
            }
            return new Snapshot(false, new byte[0], "absent");
        }
        Path path = pathValidator.resolveInside(resourceRoot, Path.of(fileName));
        Snapshot snapshot = snapshot(path);
        if (!snapshot.exists() || !expectedSha256.equals(snapshot.sha256())) {
            throw new PatcherException("Resource-pack recovery snapshot failed validation");
        }
        return snapshot;
    }

    private static void restore(
        final Path target,
        final Snapshot source,
        final String publishedSha256,
        final String description
    ) {
        try {
            if (Files.exists(target)) {
                if (!Files.isRegularFile(target)) {
                    throw new PatcherException("Refusing to restore over a non-file " + description);
                }
                String current = sha256(Files.readAllBytes(target));
                if (source.exists() && source.sha256().equals(current)) {
                    return;
                }
                if (!publishedSha256.equals(current)) {
                    throw new PatcherException(
                        "Refusing to restore " + description + " because it changed after publication"
                    );
                }
            } else if (!source.exists()) {
                return;
            }
            if (source.exists()) {
                Files.createDirectories(target.getParent());
                Path temporary = target.resolveSibling(
                    target.getFileName() + ".sculk-restore-" + UUID.randomUUID() + ".tmp"
                );
                try {
                    Files.write(temporary, source.bytes());
                    try {
                        Files.move(
                            temporary,
                            target,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE
                        );
                    } catch (AtomicMoveNotSupportedException | UnsupportedOperationException exception) {
                        Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                } finally {
                    Files.deleteIfExists(temporary);
                }
            } else {
                Files.deleteIfExists(target);
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to restore " + description, exception);
        }
    }

    private static void requireHash(
        final Path path,
        final String expectedSha256,
        final String description
    ) {
        try {
            if (!Files.isRegularFile(path)
                || !expectedSha256.equals(sha256(Files.readAllBytes(path)))) {
                throw new PatcherException(description + " publication validation failed");
            }
        } catch (IOException exception) {
            throw new PatcherException("Failed to validate " + description, exception);
        }
    }

    private static String sha256(final byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(bytes)
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", exception);
        }
    }

    private record Snapshot(boolean exists, byte[] bytes, String sha256) {
        private Snapshot {
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return this.bytes.clone();
        }
    }

    private record EmbeddedPack(byte[] bytes, PackFormat format) {
        private EmbeddedPack {
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return this.bytes.clone();
        }
    }

    record PackFormat(long major, long minor) {
        private int compareTo(final PackFormat other) {
            int majorComparison = Long.compare(this.major, other.major);
            return majorComparison != 0 ? majorComparison : Long.compare(this.minor, other.minor);
        }

        String display() {
            return this.minor == 0L ? Long.toString(this.major) : this.major + "." + this.minor;
        }
    }
}
