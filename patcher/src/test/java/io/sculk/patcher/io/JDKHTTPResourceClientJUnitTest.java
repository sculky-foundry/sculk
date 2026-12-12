package io.sculk.patcher.io;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.PatcherException;
import java.io.IOException;
import java.io.InputStream;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(value = 10, unit = TimeUnit.SECONDS)
final class JDKHTTPResourceClientJUnitTest {
    private static final URI RESOURCE = URI.create("https://example.test/runtime.jar");

    @TempDir
    Path tempRoot;

    @Test
    void mojangPolicyAllowsOfficialLauncherLibrariesHost() {
        assertDoesNotThrow(() -> HTTPDownloadPolicy.mojang().requireAllowed(
            URI.create("https://libraries.minecraft.net/com/mojang/brigadier/1.3.11/brigadier-1.3.11.jar")
        ));
    }

    @Test
    void invalidContentLengthClosesTheMetadataResponse() {
        TrackingInputStream input = new ZeroBulkReadInputStream(new byte[] {1});
        JDKHTTPResourceClient client = client(input, Optional.of(-1L), 32L);

        assertThrows(PatcherException.class, () -> client.getString(RESOURCE));

        assertTrue(input.closed(), "rejected response headers must not leak the body");
    }

    @Test
    void invalidContentLengthClosesTheDownloadResponseAndPreservesTheTarget() throws Exception {
        TrackingInputStream input = new ZeroBulkReadInputStream(new byte[] {1});
        JDKHTTPResourceClient client = client(input, Optional.of(-1L), 32L);
        Path destination = this.tempRoot.resolve("runtime.jar");
        Files.write(destination, new byte[] {9});

        assertThrows(PatcherException.class, () -> client.downloadTo(RESOURCE, destination));

        assertTrue(input.closed(), "rejected response headers must not leak the body");
        assertArrayEquals(new byte[] {9}, Files.readAllBytes(destination));
        assertNoTemporaryDownloads(this.tempRoot);
    }

    @Test
    void headerRejectionPreservesThePrimaryFailureWhenClosingFails() {
        IOException cleanupFailure = new IOException("close failed");
        InputStream input = new java.io.ByteArrayInputStream(new byte[0]) {
            @Override
            public void close() throws IOException {
                throw cleanupFailure;
            }
        };
        JDKHTTPResourceClient client = client(input, Optional.of(2048L), 32L);

        PatcherException failure = assertThrows(PatcherException.class, () -> client.getString(RESOURCE));

        assertTrue(failure.getMessage().contains("size limit"));
        assertArrayEquals(new Throwable[] {cleanupFailure}, failure.getSuppressed());
    }

    @Test
    void httpStatusRejectionPreservesThePrimaryFailureWhenClosingFails() {
        IOException cleanupFailure = new IOException("close failed");
        InputStream input = new java.io.ByteArrayInputStream(new byte[0]) {
            @Override
            public void close() throws IOException {
                throw cleanupFailure;
            }
        };
        JDKHTTPResourceClient client = new JDKHTTPResourceClient(
            new StaticHTTPClient(() -> input, Optional.empty(), null, 503), policy(32L)
        );

        PatcherException failure = assertThrows(PatcherException.class, () -> client.getString(RESOURCE));
        assertTrue(failure.getMessage().contains("HTTP 503"));
        assertArrayEquals(new Throwable[] {cleanupFailure}, failure.getSuppressed());
    }

    @Test
    void requestTimeoutCoversAStalledResponseBody() throws Exception {
        var releaseBody = new java.util.concurrent.CountDownLatch(1);
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/runtime.jar", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 2);
                exchange.getResponseBody().write(1);
                exchange.getResponseBody().flush();
                try {
                    releaseBody.await();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        server.start();
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (var http = HttpClient.newHttpClient()) {
            var policy = new HTTPDownloadPolicy(
                Duration.ofSeconds(1), Duration.ofMillis(200), Duration.ofMillis(200),
                0, "Sculk-Test", 1024L, 1024L,
                java.util.Set.of("http"), java.util.Set.of("127.0.0.1")
            );
            var client = new JDKHTTPResourceClient(http, policy);
            Path destination = this.tempRoot.resolve("runtime.jar");
            Files.write(destination, new byte[] {9});
            var transfer = executor.submit(() -> {
                client.downloadTo(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/runtime.jar"), destination);
                return null;
            });
            try {
                var failure = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> transfer.get(3, TimeUnit.SECONDS));
                assertTrue(failure.getCause() instanceof IOException, failure::toString);
                assertArrayEquals(new byte[] {9}, Files.readAllBytes(destination));
                assertNoTemporaryDownloads(this.tempRoot);
            } finally {
                releaseBody.countDown();
                transfer.cancel(true);
                executor.shutdownNow();
            }
        } finally {
            releaseBody.countDown();
            executor.shutdownNow();
            server.stop(0);
        }
    }

    @Test
    void zeroLengthBulkReadsStillEnforceTheDownloadLimit() {
        TrackingInputStream input = new ZeroBulkReadInputStream(new byte[] {1, 2, 3});
        JDKHTTPResourceClient client = client(input, Optional.empty(), 2L);
        Path destination = this.tempRoot.resolve("runtime.jar");

        assertThrows(PatcherException.class, () -> client.downloadTo(RESOURCE, destination));

        assertTrue(input.closed());
        assertFalse(Files.exists(destination));
        assertNoTemporaryDownloads(this.tempRoot);
    }

    @Test
    void aResponseExactlyAtTheLimitIsPublished() throws Exception {
        byte[] content = new byte[] {1, 2, 3};
        TrackingInputStream input = new ZeroBulkReadInputStream(content);
        JDKHTTPResourceClient client = client(input, Optional.of((long) content.length), content.length);
        Path destination = this.tempRoot.resolve("runtime.jar");
        Files.write(destination, new byte[] {9});

        client.downloadTo(RESOURCE, destination);

        assertTrue(input.closed());
        assertArrayEquals(content, Files.readAllBytes(destination));
        assertNoTemporaryDownloads(this.tempRoot);
    }

    @Test
    void interruptedResponseNeverReplacesExistingTargetAndCleansTemporaryFile() throws Exception {
        byte[] previous = new byte[] {9, 9, 9};
        Path destination = this.tempRoot.resolve("runtime.jar");
        Files.write(destination, previous);
        TrackingInputStream input = new FailingInputStream(new byte[] {1, 2}, new IOException("connection reset"));
        JDKHTTPResourceClient client = client(input, Optional.empty(), 32L);

        assertThrows(IOException.class, () -> client.downloadTo(RESOURCE, destination));

        assertTrue(input.closed());
        assertArrayEquals(previous, Files.readAllBytes(destination));
        assertNoTemporaryDownloads(this.tempRoot);
    }

    @Test
    void responseAndOutputAreClosedBeforeForceAndMove() throws Exception {
        byte[] content = new byte[] {4, 5, 6};
        TrackingInputStream input = new ZeroBulkReadInputStream(content);
        TestFileOperations operations = new TestFileOperations(input);
        JDKHTTPResourceClient client = client(
            input,
            Optional.empty(),
            32L,
            operations,
            (source, target, failure) -> {
                throw new AssertionError("Unexpected fallback");
            }
        );
        Path destination = this.tempRoot.resolve("runtime.jar");

        client.downloadTo(RESOURCE, destination);

        assertTrue(input.closed());
        assertTrue(operations.forcedAfterClose);
        assertTrue(operations.movedAfterClose);
        assertArrayEquals(content, Files.readAllBytes(destination));
        assertNoTemporaryDownloads(this.tempRoot);
    }

    @Test
    void moveFailurePreservesExistingTargetAndCleansTemporaryFile() throws Exception {
        IOException moveFailure = new IOException("move denied");
        byte[] previous = new byte[] {8, 8};
        Path destination = this.tempRoot.resolve("runtime.jar");
        Files.write(destination, previous);
        TrackingInputStream input = new ZeroBulkReadInputStream(new byte[] {1, 2});
        TestFileOperations operations = new TestFileOperations(input);
        operations.moveFailure = moveFailure;
        JDKHTTPResourceClient client = client(
            input,
            Optional.empty(),
            32L,
            operations,
            (source, target, failure) -> {
                throw new AssertionError("Unexpected fallback");
            }
        );

        IOException thrown = assertThrows(
            IOException.class,
            () -> client.downloadTo(RESOURCE, destination)
        );

        org.junit.jupiter.api.Assertions.assertSame(moveFailure, thrown);
        assertArrayEquals(previous, Files.readAllBytes(destination));
        assertNoTemporaryDownloads(this.tempRoot);
    }

    @Test
    void cleanupFailureIsSuppressedByThePrimaryMoveFailure() {
        IOException moveFailure = new IOException("move denied");
        IOException cleanupFailure = new IOException("cleanup denied");
        TrackingInputStream input = new ZeroBulkReadInputStream(new byte[] {1, 2});
        TestFileOperations operations = new TestFileOperations(input);
        operations.moveFailure = moveFailure;
        operations.cleanupFailure = cleanupFailure;
        JDKHTTPResourceClient client = client(
            input,
            Optional.empty(),
            32L,
            operations,
            (source, target, failure) -> {
                throw new AssertionError("Unexpected fallback");
            }
        );

        IOException thrown = assertThrows(
            IOException.class,
            () -> client.downloadTo(RESOURCE, this.tempRoot.resolve("runtime.jar"))
        );

        org.junit.jupiter.api.Assertions.assertSame(moveFailure, thrown);
        assertArrayEquals(new Throwable[] {cleanupFailure}, thrown.getSuppressed());
    }

    @Test
    void nonAtomicMoveFallbackIsReported() throws Exception {
        AtomicReference<Throwable> reportedFailure = new AtomicReference<>();
        TrackingInputStream input = new ZeroBulkReadInputStream(new byte[] {1, 2});
        TestFileOperations operations = new TestFileOperations(input);
        operations.atomicMove = false;
        JDKHTTPResourceClient client = client(
            input,
            Optional.empty(),
            32L,
            operations,
            (source, target, failure) -> reportedFailure.set(failure)
        );

        client.downloadTo(RESOURCE, this.tempRoot.resolve("runtime.jar"));

        org.junit.jupiter.api.Assertions.assertSame(
            operations.atomicMoveUnsupported,
            reportedFailure.get()
        );
    }

    @Test
    void interruptedRequestRestoresTheInterruptStatusAndPublishesNothing() {
        HTTPDownloadPolicy policy = policy(32L);
        JDKHTTPResourceClient client = new JDKHTTPResourceClient(
            new StaticHTTPClient(
                () -> new ZeroBulkReadInputStream(new byte[0]),
                Optional.empty(),
                new InterruptedException("interrupted")
            ),
            policy
        );
        Path destination = this.tempRoot.resolve("runtime.jar");
        assertFalse(Thread.currentThread().isInterrupted());

        assertThrows(InterruptedException.class, () -> client.downloadTo(RESOURCE, destination));

        assertTrue(Thread.interrupted(), "download must restore the caller interrupt status");
        assertFalse(Files.exists(destination));
        assertNoTemporaryDownloads(this.tempRoot);
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void defaultFileOperationsReplaceAnExistingWindowsTarget() throws Exception {
        byte[] content = new byte[] {4, 5, 6};
        TrackingInputStream input = new ZeroBulkReadInputStream(content);
        JDKHTTPResourceClient client = client(input, Optional.empty(), 32L);
        Path destination = this.tempRoot.resolve("runtime.jar");
        Files.write(destination, new byte[] {0});

        client.downloadTo(RESOURCE, destination);

        assertArrayEquals(content, Files.readAllBytes(destination));
    }

    private static JDKHTTPResourceClient client(
        final InputStream input,
        final Optional<Long> contentLength,
        final long maximumDownloadBytes
    ) {
        return new JDKHTTPResourceClient(
            new StaticHTTPClient(() -> input, contentLength),
            policy(maximumDownloadBytes)
        );
    }

    private static JDKHTTPResourceClient client(
        final InputStream input,
        final Optional<Long> contentLength,
        final long maximumDownloadBytes,
        final JDKHTTPResourceClient.DownloadFileOperations fileOperations,
        final JDKHTTPResourceClient.DownloadDiagnostics diagnostics
    ) {
        return new JDKHTTPResourceClient(
            new StaticHTTPClient(() -> input, contentLength),
            policy(maximumDownloadBytes),
            fileOperations,
            diagnostics
        );
    }

    private static HTTPDownloadPolicy policy(final long maximumDownloadBytes) {
        return new HTTPDownloadPolicy(
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            0,
            "Sculk-Test",
            1024L,
            maximumDownloadBytes,
            java.util.Set.of("https"),
            java.util.Set.of("example.test")
        );
    }

    private static void assertNoTemporaryDownloads(final Path directory) {
        try (java.util.stream.Stream<Path> files = Files.list(directory)) {
            assertFalse(
                files.anyMatch(path -> path.getFileName().toString().contains(".http-")),
                "HTTP temporary files must be removed"
            );
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }
    }

    private abstract static class TrackingInputStream extends InputStream {
        private boolean closed;

        final boolean closed() {
            return this.closed;
        }

        @Override
        public void close() {
            this.closed = true;
        }
    }

    private static final class ZeroBulkReadInputStream extends TrackingInputStream {
        private final byte[] content;
        private int offset;

        private ZeroBulkReadInputStream(final byte[] content) {
            this.content = content.clone();
        }

        @Override
        public int read(final byte[] buffer, final int offset, final int length) {
            return this.offset == this.content.length ? -1 : 0;
        }

        @Override
        public int read() {
            if (this.offset == this.content.length) {
                return -1;
            }
            return this.content[this.offset++] & 0xFF;
        }
    }

    private static final class FailingInputStream extends TrackingInputStream {
        private final byte[] prefix;
        private final IOException failure;
        private boolean prefixRead;

        private FailingInputStream(final byte[] prefix, final IOException failure) {
            this.prefix = prefix.clone();
            this.failure = failure;
        }

        @Override
        public int read(final byte[] buffer, final int offset, final int length) throws IOException {
            if (this.prefixRead) {
                throw this.failure;
            }
            this.prefixRead = true;
            System.arraycopy(this.prefix, 0, buffer, offset, this.prefix.length);
            return this.prefix.length;
        }

        @Override
        public int read() throws IOException {
            throw this.failure;
        }
    }

    private static final class StaticHTTPClient extends HttpClient {
        private final Supplier<InputStream> input;
        private final Optional<Long> contentLength;
        private final InterruptedException interruption;
        private final int status;

        private StaticHTTPClient(
            final Supplier<InputStream> input,
            final Optional<Long> contentLength
        ) {
            this(input, contentLength, null);
        }

        private StaticHTTPClient(
            final Supplier<InputStream> input,
            final Optional<Long> contentLength,
            final InterruptedException interruption
        ) {
            this(input, contentLength, interruption, 200);
        }

        private StaticHTTPClient(
            final Supplier<InputStream> input,
            final Optional<Long> contentLength,
            final InterruptedException interruption,
            final int status
        ) {
            this.input = input;
            this.contentLength = contentLength;
            this.interruption = interruption;
            this.status = status;
        }

        @Override
        public Optional<CookieHandler> cookieHandler() {
            return Optional.empty();
        }

        @Override
        public Optional<Duration> connectTimeout() {
            return Optional.of(Duration.ofSeconds(1));
        }

        @Override
        public Redirect followRedirects() {
            return Redirect.NEVER;
        }

        @Override
        public Optional<ProxySelector> proxy() {
            return Optional.empty();
        }

        @Override
        public SSLContext sslContext() {
            try {
                return SSLContext.getDefault();
            } catch (java.security.NoSuchAlgorithmException exception) {
                throw new AssertionError(exception);
            }
        }

        @Override
        public SSLParameters sslParameters() {
            return new SSLParameters();
        }

        @Override
        public Optional<Authenticator> authenticator() {
            return Optional.empty();
        }

        @Override
        public Version version() {
            return Version.HTTP_1_1;
        }

        @Override
        public Optional<Executor> executor() {
            return Optional.empty();
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> HttpResponse<T> send(
            final HttpRequest request,
            final HttpResponse.BodyHandler<T> responseBodyHandler
        ) throws InterruptedException {
            if (this.interruption != null) {
                throw this.interruption;
            }
            return (HttpResponse<T>) new StaticHTTPResponse(
                request,
                this.input.get(),
                this.contentLength,
                this.status
            );
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
            final HttpRequest request,
            final HttpResponse.BodyHandler<T> responseBodyHandler
        ) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
            final HttpRequest request,
            final HttpResponse.BodyHandler<T> responseBodyHandler,
            final HttpResponse.PushPromiseHandler<T> pushPromiseHandler
        ) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class TestFileOperations
        implements JDKHTTPResourceClient.DownloadFileOperations {
        private final TrackingInputStream input;
        private boolean outputClosed;
        private boolean forcedAfterClose;
        private boolean movedAfterClose;
        private boolean atomicMove = true;
        private IOException moveFailure;
        private IOException cleanupFailure;
        private final IOException atomicMoveUnsupported = new IOException(
            "atomic move unsupported"
        );

        private TestFileOperations(final TrackingInputStream input) {
            this.input = input;
        }

        @Override
        public java.io.OutputStream openOutput(final Path path) throws IOException {
            java.io.OutputStream delegate = Files.newOutputStream(path);
            return new java.io.FilterOutputStream(delegate) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        TestFileOperations.this.outputClosed = true;
                    }
                }
            };
        }

        @Override
        public void force(final Path path) {
            this.forcedAfterClose = this.outputClosed && this.input.closed();
            assertTrue(this.forcedAfterClose, "force must run after both resources close");
        }

        @Override
        public JDKHTTPResourceClient.MoveResult moveReplacing(
            final Path source,
            final Path target
        ) throws IOException {
            this.movedAfterClose = this.outputClosed && this.input.closed();
            assertTrue(this.movedAfterClose, "move must run after both resources close");
            if (this.moveFailure != null) {
                throw this.moveFailure;
            }
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
            return this.atomicMove
                ? JDKHTTPResourceClient.MoveResult.atomicMove()
                : JDKHTTPResourceClient.MoveResult.nonAtomicMove(
                    this.atomicMoveUnsupported
                );
        }

        @Override
        public boolean deleteIfExists(final Path path) throws IOException {
            if (this.cleanupFailure != null) {
                throw this.cleanupFailure;
            }
            return Files.deleteIfExists(path);
        }
    }

    private record StaticHTTPResponse(
        HttpRequest request,
        InputStream body,
        Optional<Long> contentLength,
        int status
    ) implements HttpResponse<InputStream> {
        @Override
        public int statusCode() {
            return this.status;
        }

        @Override
        public Optional<HttpResponse<InputStream>> previousResponse() {
            return Optional.empty();
        }

        @Override
        public HttpHeaders headers() {
            Map<String, List<String>> values = this.contentLength
                .map(length -> Map.of("Content-Length", List.of(Long.toString(length))))
                .orElseGet(Map::of);
            return HttpHeaders.of(values, (name, value) -> true);
        }

        @Override
        public Optional<SSLSession> sslSession() {
            return Optional.empty();
        }

        @Override
        public URI uri() {
            return this.request.uri();
        }

        @Override
        public HttpClient.Version version() {
            return HttpClient.Version.HTTP_1_1;
        }
    }
}
