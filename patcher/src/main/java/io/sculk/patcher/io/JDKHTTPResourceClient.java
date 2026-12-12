package io.sculk.patcher.io;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.SculkFailurePolicy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.OptionalLong;
import java.util.UUID;

public final class JDKHTTPResourceClient implements HTTPResourceClient {
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final System.Logger LOGGER = System.getLogger(
        JDKHTTPResourceClient.class.getName()
    );

    private final HttpClient httpClient;
    private final HTTPDownloadPolicy policy;
    private final DownloadFileOperations fileOperations;
    private final DownloadDiagnostics diagnostics;

    public JDKHTTPResourceClient() {
        this(HTTPDownloadPolicy.mojang());
    }

    public JDKHTTPResourceClient(final HTTPDownloadPolicy policy) {
        this(
            HttpClient.newBuilder()
                .connectTimeout(policy.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build(),
            policy
        );
    }

    public JDKHTTPResourceClient(
        final HttpClient httpClient,
        final HTTPDownloadPolicy policy
    ) {
        this(
            httpClient,
            policy,
            new JDKDownloadFileOperations(),
            (source, target, failure) -> LOGGER.log(
                System.Logger.Level.WARNING,
                "SCULK-HTTP-ATOMIC-MOVE-FALLBACK source={0} target={1} reason={2}",
                source,
                target,
                failure.toString()
            )
        );
    }

    JDKHTTPResourceClient(
        final HttpClient httpClient,
        final HTTPDownloadPolicy policy,
        final DownloadFileOperations fileOperations,
        final DownloadDiagnostics diagnostics
    ) {
        this.httpClient = httpClient;
        this.policy = policy;
        this.fileOperations = fileOperations;
        this.diagnostics = diagnostics;
    }

    @Override
    public String getString(final URI uri) throws IOException, InterruptedException {
        try (ResponseBody response = this.open(
            uri,
            this.policy.metadataRequestTimeout(),
            this.policy.maximumMetadataBytes()
        )) {
            byte[] body = readBounded(
                response.input(),
                this.policy.maximumMetadataBytes(),
                response.contentLength(),
                uri
            );
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    @Override
    public void downloadTo(
        final URI uri,
        final Path destination
    ) throws IOException, InterruptedException {
        Path absoluteDestination = destination.toAbsolutePath().normalize();
        Path parent = absoluteDestination.getParent();
        if (parent == null) {
            throw new PatcherException("Download destination requires a parent directory");
        }
        Files.createDirectories(parent);
        Path temporary = parent.resolve(
            absoluteDestination.getFileName() + ".http-" + UUID.randomUUID() + ".tmp"
        );
        Throwable primaryFailure = null;
        try {
            try (
                ResponseBody response = this.open(
                    uri,
                    this.policy.downloadRequestTimeout(),
                    this.policy.maximumDownloadBytes()
                );
                OutputStream output = this.fileOperations.openOutput(temporary)
            ) {
                copyBounded(
                    response.input(),
                    output,
                    this.policy.maximumDownloadBytes(),
                    response.contentLength(),
                    uri
                );
                output.flush();
            }
            this.fileOperations.force(temporary);
            MoveResult moveResult = this.fileOperations.moveReplacing(
                temporary,
                absoluteDestination
            );
            if (!moveResult.atomic()) {
                this.diagnostics.nonAtomicMoveFallback(
                    temporary,
                    absoluteDestination,
                    moveResult.fallbackReason()
                );
            }
        } catch (InterruptedException failure) {
            primaryFailure = failure;
            Thread.currentThread().interrupt();
            throw failure;
        } catch (IOException | RuntimeException | Error failure) {
            primaryFailure = failure;
            throw failure;
        } finally {
            try {
                this.fileOperations.deleteIfExists(temporary);
            } catch (IOException cleanupFailure) {
                if (primaryFailure != null) {
                    SculkFailurePolicy.attach(primaryFailure, cleanupFailure);
                } else {
                    throw cleanupFailure;
                }
            }
        }
    }

    private ResponseBody open(
        final URI initialURI,
        final Duration timeout,
        final long maximumBytes
    ) throws IOException, InterruptedException {
        URI current = initialURI;
        for (int redirects = 0; ; redirects++) {
            this.policy.requireAllowed(current);
            HttpRequest request = HttpRequest.newBuilder(current)
                .timeout(timeout)
                .header("User-Agent", this.policy.userAgent())
                .header("Accept-Encoding", "identity")
                .GET()
                .build();
            HttpResponse<InputStream> response = this.httpClient.send(
                request,
                HttpResponse.BodyHandlers.ofInputStream()
            );
            int status = response.statusCode();
            if (status == 200) {
                try {
                    OptionalLong contentLength = contentLength(response.headers(), current);
                    if (contentLength.isPresent() && contentLength.getAsLong() > maximumBytes) {
                        throw new PatcherException(
                            "HTTP response exceeds configured size limit for " + current
                        );
                    }
                    return new ResponseBody(response.body(), contentLength);
                } catch (RuntimeException | Error failure) {
                    try {
                        response.body().close();
                    } catch (IOException | RuntimeException | Error cleanupFailure) {
                        SculkFailurePolicy.attach(failure, cleanupFailure);
                    }
                    throw failure;
                }
            }
            try (InputStream ignored = response.body()) {
                if (!isRedirect(status)) {
                    throw new PatcherException("HTTP " + status + " while fetching " + current);
                }
                if (redirects >= this.policy.maximumRedirects()) {
                    throw new PatcherException(
                        "HTTP redirect limit exceeded while fetching " + initialURI
                    );
                }
                java.util.Optional<String> locationHeader = response.headers().firstValue(
                    "Location"
                );
                if (locationHeader.isEmpty()) {
                    throw new PatcherException(
                        "HTTP redirect is missing Location while fetching " + current
                    );
                }
                String location = locationHeader.orElseThrow();
                current = current.resolve(location);
            }
        }
    }

    private static OptionalLong contentLength(
        final HttpHeaders headers,
        final URI uri
    ) {
        OptionalLong length = headers.firstValueAsLong("Content-Length");
        if (length.isPresent() && length.getAsLong() < 0L) {
            throw new PatcherException("Invalid negative HTTP Content-Length for " + uri);
        }
        return length;
    }

    private static byte[] readBounded(
        final InputStream input,
        final long maximumBytes,
        final OptionalLong expectedBytes,
        final URI uri
    ) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        copyBounded(input, output, maximumBytes, expectedBytes, uri);
        return output.toByteArray();
    }

    private static void copyBounded(
        final InputStream input,
        final OutputStream output,
        final long maximumBytes,
        final OptionalLong expectedBytes,
        final URI uri
    ) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        long total = 0L;
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (read == 0) {
                int single = input.read();
                if (single == -1) {
                    break;
                }
                total++;
                requireWithinLimit(total, maximumBytes, uri);
                output.write(single);
            } else {
                total += read;
                requireWithinLimit(total, maximumBytes, uri);
                output.write(buffer, 0, read);
            }
        }
        if (expectedBytes.isPresent() && total != expectedBytes.getAsLong()) {
            throw new PatcherException(
                "HTTP response length mismatch for "
                    + uri
                    + ": expected "
                    + expectedBytes.getAsLong()
                    + ", received "
                    + total
            );
        }
    }

    private static void requireWithinLimit(
        final long total,
        final long maximumBytes,
        final URI uri
    ) {
        if (total > maximumBytes) {
            throw new PatcherException(
                "HTTP response exceeds configured size limit for " + uri
            );
        }
    }

    private static boolean isRedirect(final int status) {
        return status == 301
            || status == 302
            || status == 303
            || status == 307
            || status == 308;
    }

    interface DownloadFileOperations {
        OutputStream openOutput(Path path) throws IOException;

        void force(Path path) throws IOException;

        MoveResult moveReplacing(Path source, Path target) throws IOException;

        boolean deleteIfExists(Path path) throws IOException;
    }

    @FunctionalInterface
    interface DownloadDiagnostics {
        void nonAtomicMoveFallback(Path source, Path target, Throwable failure);
    }

    record MoveResult(boolean atomic, Throwable fallbackReason) {
        MoveResult {
            if (atomic && fallbackReason != null) {
                throw new IllegalArgumentException(
                    "Atomic move result must not include a fallback reason"
                );
            }
            if (!atomic && fallbackReason == null) {
                throw new IllegalArgumentException(
                    "Non-atomic move result requires a fallback reason"
                );
            }
        }

        static MoveResult atomicMove() {
            return new MoveResult(true, null);
        }

        static MoveResult nonAtomicMove(final Throwable fallbackReason) {
            return new MoveResult(false, fallbackReason);
        }
    }

    private static final class JDKDownloadFileOperations implements DownloadFileOperations {
        @Override
        public OutputStream openOutput(final Path path) throws IOException {
            return Files.newOutputStream(path);
        }

        @Override
        public void force(final Path path) throws IOException {
            try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
        }

        @Override
        public MoveResult moveReplacing(final Path source, final Path target) throws IOException {
            try {
                Files.move(
                    source,
                    target,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                );
                return MoveResult.atomicMove();
            } catch (
                AtomicMoveNotSupportedException | UnsupportedOperationException atomicFailure
            ) {
                try {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                    return MoveResult.nonAtomicMove(atomicFailure);
                } catch (IOException | RuntimeException fallbackFailure) {
                    fallbackFailure.addSuppressed(atomicFailure);
                    throw fallbackFailure;
                }
            }
        }

        @Override
        public boolean deleteIfExists(final Path path) throws IOException {
            return Files.deleteIfExists(path);
        }
    }

    private record ResponseBody(InputStream input, OptionalLong contentLength)
        implements AutoCloseable {
        @Override
        public void close() throws IOException {
            this.input.close();
        }
    }
}
