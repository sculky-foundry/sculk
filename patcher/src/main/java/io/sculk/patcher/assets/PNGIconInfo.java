package io.sculk.patcher.assets;

import java.nio.file.Path;

public record PNGIconInfo(
    Path path,
    int width,
    int height,
    boolean alpha
) {
    public boolean square() {
        return this.width == this.height;
    }

    public String dimensions() {
        return this.width + "x" + this.height;
    }
}
