package io.sculk.patcher.assets;

import java.nio.file.Path;
import java.util.Optional;

public record ServerIconInstallPlan(
    Optional<AssetResource> sourceIcon,
    Path targetIcon,
    Optional<PNGIconInfo> iconInfo,
    boolean copyPlanned
) {
    public String reportLine() {
        if (!this.copyPlanned) {
            return "serverIcon=none";
        }

        PNGIconInfo info = this.iconInfo.orElseThrow();
        return "serverIcon=" + this.targetIcon
            + " source=" + this.sourceIcon.orElseThrow()
            + " dimensions=" + info.dimensions();
    }
}
