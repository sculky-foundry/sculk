package io.sculk.patcher.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.sculk.patcher.assets.BrandAssets;
import io.sculk.patcher.io.WorkspacePathValidator;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(30)
final class LauncherProfilePlannerJUnitTest {
    @TempDir
    Path minecraft;

    @Test
    void launcherIconFollowsExactSourceChannelAfterPreviewBecomesStable() {
        Path workspace = Path.of("").toAbsolutePath().normalize();
        var planner = new LauncherProfilePlanner(new WorkspacePathValidator(), workspace);
        assertEquals(BrandAssets.LAUNCHER_ICON.toString().replace('\\', '/'),
            planner.plan(this.minecraft, "26.3", "26.3", true).plannedProfileIcon().orElseThrow().entry());
        assertEquals(BrandAssets.PREVIEW_LAUNCHER_ICON.toString().replace('\\', '/'),
            planner.plan(this.minecraft, "26.3", "26.3-pre-2", true).plannedProfileIcon().orElseThrow().entry());
        assertEquals(BrandAssets.PREVIEW_LAUNCHER_ICON.toString().replace('\\', '/'),
            planner.plan(this.minecraft, "26.4", "26.4-snapshot-5", true).plannedProfileIcon().orElseThrow().entry());
    }
}
