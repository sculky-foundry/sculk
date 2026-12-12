package io.sculk.patcher.mojang;

import java.net.URI;

public record DownloadDescriptor(URI url, String sha1, long size) {
}
