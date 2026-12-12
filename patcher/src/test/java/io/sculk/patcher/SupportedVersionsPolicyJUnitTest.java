package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.manifest.InstallerStatus;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersions;
import io.sculk.patcher.manifest.SupportedVersionsLoader;
import io.sculk.patcher.release.ReleaseStatus;
import io.sculk.patcher.verify.ValidationStatusLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class SupportedVersionsPolicyJUnitTest {
    @TempDir
    Path tempRoot;

    @Test
    void repositoryRecommendationIsTheNewestStableSupportedVersion() {
        SupportedVersions catalog = repositoryCatalog();
        SupportedVersion recommended = catalog.recommended();

        assertEquals("26.4", recommended.id());
        assertEquals(InstallerStatus.RECOMMENDED, recommended.installerStatus());
        assertTrue(recommended.releaseOnly());
        assertEquals(
            5,
            catalog.versions().stream()
                .filter(version -> version.installerStatus() == InstallerStatus.SUPPORTED)
                .count(),
            "older stable versions remain supported"
        );
    }

    @Test
    void recommendationDoesNotPromoteValidationStatus() {
        SupportedVersions catalog = repositoryCatalog();
        var validation = new ValidationStatusLoader().load(Path.of("manifests", "validation-status.json"));

        var recommendedClient = validation.require("26.4", RuntimeTarget.CLIENT);
        assertEquals(ReleaseStatus.INSPECTED, recommendedClient.status());
        assertTrue(recommendedClient.evidenceIdentitySHA256().isEmpty());
        assertEquals("26.4", catalog.recommended().id());
    }

    @Test
    void rejectsMissingRecommendation() throws Exception {
        String manifest = repositoryManifest().replace(
            "\"installerStatus\": \"recommended\"",
            "\"installerStatus\": \"supported\""
        );

        PatcherException failure = assertThrows(PatcherException.class, () -> load(manifest));
        assertTrue(failure.getMessage().contains("exactly one recommended entry, found 0"));
    }

    @Test
    void rejectsMultipleRecommendations() throws Exception {
        String manifest = replaceStatus(repositoryManifest(), "26.1", "recommended");

        PatcherException failure = assertThrows(PatcherException.class, () -> load(manifest));
        assertTrue(failure.getMessage().contains("exactly one recommended entry, found 2"));
    }

    @Test
    void rejectsPreviewRecommendation() throws Exception {
        String original = repositoryManifest();
        int start = original.indexOf("\"id\": \"26.4\"");
        String manifest = original.substring(0, start)
            + original.substring(start).replace("\"releaseOnly\": true", "\"releaseOnly\": false");

        PatcherException failure = assertThrows(PatcherException.class, () -> load(manifest));
        assertTrue(failure.getMessage().contains("releaseOnly=true"));
    }

    @Test
    void rejectsOlderStableRecommendation() throws Exception {
        String withoutLatestRecommendation = replaceStatus(repositoryManifest(), "26.4", "supported");
        String manifest = replaceStatus(withoutLatestRecommendation, "26.1.2", "recommended");

        PatcherException failure = assertThrows(PatcherException.class, () -> load(manifest));
        assertTrue(failure.getMessage().contains("is not the highest stable supported version 26.4"));
    }

    @Test
    void stableOrderingIsSemanticRatherThanLexicographic() throws Exception {
        String manifest = repositoryManifest().replace(
            "\"id\": \"26.1.2\"",
            "\"id\": \"26.10\""
        );

        PatcherException failure = assertThrows(PatcherException.class, () -> load(manifest));
        assertTrue(failure.getMessage().contains("is not the highest stable supported version 26.10"));
    }

    private SupportedVersions repositoryCatalog() {
        return new SupportedVersionsLoader().load(Path.of("manifests", "supported-versions.json"));
    }

    private String repositoryManifest() throws Exception {
        return Files.readString(Path.of("manifests", "supported-versions.json"));
    }

    private SupportedVersions load(final String manifest) throws Exception {
        Path path = this.tempRoot.resolve("supported-versions-" + Math.abs(manifest.hashCode()) + ".json");
        Files.writeString(path, manifest);
        return new SupportedVersionsLoader().load(path);
    }

    private static String replaceStatus(final String manifest, final String version, final String replacement) {
        String marker = "\"id\": \"" + version + "\"";
        int versionStart = manifest.indexOf(marker);
        if (versionStart < 0) {
            throw new IllegalArgumentException("Missing test version " + version);
        }
        int statusStart = manifest.indexOf("\"installerStatus\": \"", versionStart);
        int valueStart = statusStart + "\"installerStatus\": \"".length();
        int valueEnd = manifest.indexOf('"', valueStart);
        return manifest.substring(0, valueStart) + replacement + manifest.substring(valueEnd);
    }
}
