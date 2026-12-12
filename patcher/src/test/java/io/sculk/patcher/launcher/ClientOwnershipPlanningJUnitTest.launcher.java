package io.sculk.patcher.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.release.ReleaseStatus;
import io.sculk.patcher.verify.SculkRemovePlanResult;
import io.sculk.patcher.verify.SculkRemovePlanner;
import io.sculk.patcher.verify.SculkRepairPlanResult;
import io.sculk.patcher.verify.SculkRepairPlanner;
import io.sculk.patcher.verify.SculkVerifyResult;
import io.sculk.patcher.verify.ValidationStatusCatalog;
import io.sculk.patcher.verify.ValidationStatusEntry;
import io.sculk.patcher.verify.VerificationFinding;
import io.sculk.patcher.verify.VerificationSeverity;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(30)
final class ClientOwnershipPlanningJUnitTest {
    private static final String VERSION = "26.1";
    private static final String SOURCE_VERSION = "26.1";
    private static final String VERSION_ID = "sculk-26.1";
    private static final String PUBLICATION_ID = "planning-publication-001";

    @TempDir
    Path root;

    private final WorkspacePathValidator pathValidator = new WorkspacePathValidator();

    @Test
    void removePlannerBlocksNameOnlyCollision() throws Exception {
        Path minecraft = this.root.resolve(".minecraft");
        Path versionDirectory = minecraft.resolve(Path.of("versions", VERSION_ID));
        Files.createDirectories(versionDirectory);
        Files.writeString(versionDirectory.resolve("keep.txt"), "user-owned");

        Files.createDirectories(minecraft);
        Files.writeString(
            minecraft.resolve("launcher_profiles.json"),
            """
            {
              "profiles": {
                "sculk-26.1": {
                  "name": "Sculk 26.1",
                  "lastVersionId": "sculk-26.1"
                }
              }
            }
            """
        );

        SculkRemovePlanResult result = this.removePlanner().plan(
            Optional.of(VERSION),
            minecraft
        );

        assertTrue(result.entries().stream().anyMatch(entry ->
            "blocked".equals(entry.action())
                && "launcher-profile".equals(entry.scope())
        ));
        assertTrue(result.entries().stream().anyMatch(entry ->
            "blocked".equals(entry.action())
                && "launcher-version-folder".equals(entry.scope())
        ));
        assertTrue(result.entries().stream().noneMatch(entry ->
            "would-remove".equals(entry.action())
        ));
    }

    @Test
    void removePlannerAllowsOnlyStronglyManagedIdentity() throws Exception {
        Path minecraft = this.root.resolve(".minecraft");
        Path versionDirectory = minecraft.resolve(Path.of("versions", VERSION_ID));
        Files.createDirectories(versionDirectory);

        Path jar = versionDirectory.resolve(VERSION_ID + ".jar");
        Files.writeString(jar, "managed-client");
        String jarHash = new SHA256Hasher().sha256(jar);

        LauncherProfileService service = new LauncherProfileService();
        Files.writeString(
            versionDirectory.resolve(VERSION_ID + ".json"),
            service.versionJson(
                VERSION,
                SOURCE_VERSION,
                jarHash,
                PUBLICATION_ID
            )
        );

        Files.writeString(
            minecraft.resolve("launcher_profiles.json"),
            """
            {
              "profiles": {
                "sculk-26.1": {
                  "name": "Sculk 26.1",
                  "type": "custom",
                  "lastVersionId": "sculk-26.1",
                  "sculk": {
                    "schemaVersion": 1,
                    "target": "client",
                    "version": "26.1",
                    "sourceVersion": "26.1",
                    "versionId": "sculk-26.1",
                    "publicationId": "planning-publication-001"
                  }
                }
              }
            }
            """
        );

        SculkRemovePlanResult result = this.removePlanner().plan(
            Optional.of(VERSION),
            minecraft
        );

        assertEquals(
            2,
            result.entries().stream()
                .filter(entry -> "would-remove".equals(entry.action()))
                .count()
        );
        assertTrue(result.entries().stream().noneMatch(entry ->
            "blocked".equals(entry.action())
        ));
    }

    @Test
    void repairPlannerRefusesUserOwnedOrAmbiguousClientState() {
        SculkRepairPlanner planner = new SculkRepairPlanner();

        for (String component : List.of(
            "installed-client-user-owned",
            "installed-client-ambiguous"
        )) {
            SculkVerifyResult verification = new SculkVerifyResult(List.of(
                new SculkVerifyResult.TargetResult(
                    VERSION,
                    RuntimeTarget.CLIENT,
                    List.of(new VerificationFinding(
                        VerificationSeverity.FAIL,
                        component,
                        "ownership is not strong",
                        "strong managed identity",
                        "collision"
                    ))
                )
            ));

            SculkRepairPlanResult plan = planner.plan(verification);

            assertTrue(plan.actions().stream().anyMatch(action ->
                "manual-client-destination-selection".equals(action.action())
            ));
            assertTrue(plan.actions().stream().noneMatch(action ->
                "repair-launcher-profile".equals(action.action())
            ));
        }
    }

    @Test
    void repairPlannerRepairsStaleManagedClientState() {
        SculkVerifyResult verification = new SculkVerifyResult(List.of(
            new SculkVerifyResult.TargetResult(
                VERSION,
                RuntimeTarget.CLIENT,
                List.of(new VerificationFinding(
                    VerificationSeverity.FAIL,
                    "installed-client-stale",
                    "managed client is stale",
                    "exact managed state",
                    "stale"
                ))
            )
        ));

        SculkRepairPlanResult plan = new SculkRepairPlanner().plan(verification);

        assertTrue(plan.actions().stream().anyMatch(action ->
            "repair-launcher-profile".equals(action.action())
        ));
        assertTrue(plan.actions().stream().noneMatch(action ->
            "manual-client-destination-selection".equals(action.action())
        ));
    }

    private SculkRemovePlanner removePlanner() {
        ValidationStatusCatalog catalog = new ValidationStatusCatalog(List.of(
            new ValidationStatusEntry(
                VERSION,
                RuntimeTarget.CLIENT,
                ReleaseStatus.INSPECTED,
                Optional.empty(),
                false,
                SOURCE_VERSION
            )
        ));
        return new SculkRemovePlanner(catalog, this.pathValidator);
    }
}
