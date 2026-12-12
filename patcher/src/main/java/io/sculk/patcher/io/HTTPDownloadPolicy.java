package io.sculk.patcher.io;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.SculkBuildVersion;
import java.net.URI;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

public record HTTPDownloadPolicy(
    Duration connectTimeout,
    Duration metadataRequestTimeout,
    Duration downloadRequestTimeout,
    int maximumRedirects,
    String userAgent,
    long maximumMetadataBytes,
    long maximumDownloadBytes,
    Set<String> allowedSchemes,
    Set<String> allowedHosts
) {
    public HTTPDownloadPolicy {
        if (connectTimeout == null || connectTimeout.isZero() || connectTimeout.isNegative()) {
            throw new IllegalArgumentException("connectTimeout must be positive");
        }
        if (metadataRequestTimeout == null
            || metadataRequestTimeout.isZero()
            || metadataRequestTimeout.isNegative()) {
            throw new IllegalArgumentException("metadataRequestTimeout must be positive");
        }
        if (downloadRequestTimeout == null
            || downloadRequestTimeout.isZero()
            || downloadRequestTimeout.isNegative()) {
            throw new IllegalArgumentException("downloadRequestTimeout must be positive");
        }
        if (maximumRedirects < 0 || maximumRedirects > 20) {
            throw new IllegalArgumentException("maximumRedirects must be between 0 and 20");
        }
        if (userAgent == null || userAgent.isBlank()) {
            throw new IllegalArgumentException("userAgent is required");
        }
        if (maximumMetadataBytes <= 0L || maximumDownloadBytes <= 0L) {
            throw new IllegalArgumentException("HTTP response limits must be positive");
        }
        allowedSchemes = Set.copyOf(allowedSchemes);
        allowedHosts = allowedHosts.stream()
            .map(host -> host.toLowerCase(Locale.ROOT))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (allowedSchemes.isEmpty() || allowedHosts.isEmpty()) {
            throw new IllegalArgumentException("HTTP allowlists must not be empty");
        }
    }

    public static HTTPDownloadPolicy mojang() {
        return new HTTPDownloadPolicy(
            Duration.ofSeconds(10),
            Duration.ofSeconds(30),
            Duration.ofMinutes(5),
            5,
            "Sculk/" + SculkBuildVersion.current(),
            8L * 1024L * 1024L,
            1024L * 1024L * 1024L,
            Set.of("https"),
            Set.of(
                "piston-meta.mojang.com",
                "piston-data.mojang.com",
                "launcher.mojang.com",
                "libraries.minecraft.net",
                "resources.download.minecraft.net"
            )
        );
    }

    public void requireAllowed(final URI uri) {
        if (uri == null || uri.getScheme() == null || uri.getHost() == null) {
            throw new PatcherException("HTTP URI must be absolute and include a host: " + uri);
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (!this.allowedSchemes.contains(scheme)) {
            throw new PatcherException("HTTP URI scheme is not allowed: " + scheme);
        }
        if (!this.allowedHosts.contains(host)) {
            throw new PatcherException("HTTP URI host is not allowed: " + host);
        }
        if (uri.getUserInfo() != null) {
            throw new PatcherException("HTTP URI user information is not allowed");
        }
    }
}
