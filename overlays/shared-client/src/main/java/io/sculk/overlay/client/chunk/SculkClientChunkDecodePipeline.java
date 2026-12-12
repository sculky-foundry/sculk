package io.sculk.overlay.client.chunk;

import io.sculk.overlay.client.diagnostics.SculkClientDiagnostics;
import io.sculk.overlay.client.runtime.SculkClientRuntimeBootstrap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.PacketListener;
import net.minecraft.network.PacketProcessor;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.levelgen.Heightmap;

public final class SculkClientChunkDecodePipeline {
    private static final long SESSION_STOP_TIMEOUT_SECONDS = 5L;
    private static final ThreadLocal<ApplyContext> APPLY_CONTEXT = new ThreadLocal<>();
    private static final SculkClientChunkDecodeSessionManager<ClientPacketListener, Session> SESSION_MANAGER =
        new SculkClientChunkDecodeSessionManager<>();

    private SculkClientChunkDecodePipeline() {
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static void ensureRunningOnSameThread(
        final Packet packet,
        final PacketListener listener,
        final PacketProcessor processor
    ) {
        if (packet instanceof ClientboundLevelChunkWithLightPacket chunkPacket
            && listener instanceof ClientPacketListener clientListener) {
            sessionFor(clientListener).prepare(SculkClientChunkPacketAccess.chunkData(chunkPacket));
        }
        PacketUtils.ensureRunningOnSameThread(packet, listener, processor);
    }

    public static FriendlyByteBuf getReadBuffer(final ClientboundLevelChunkPacketData data) {
        Objects.requireNonNull(data, "data");
        FriendlyByteBuf buffer = data.getReadBuffer();
        Session session = SESSION_MANAGER.current();
        if (session == null) {
            return buffer;
        }

        SculkBoundedPreparationRegistry.Claim<PreparedSections> claim = SESSION_MANAGER.withCurrent(
            session,
            () -> session.claim(data),
            null
        );
        if (claim == null) {
            return buffer;
        }

        ApplyContext previous = APPLY_CONTEXT.get();
        if (previous != null) {
            APPLY_CONTEXT.remove();
            previous.close();
            previous.session.contextResets.increment();
        }
        APPLY_CONTEXT.set(new ApplyContext(session, claim, buffer.readerIndex()));
        return buffer;
    }

    public static LevelChunk replaceWithPacketData(
        final ClientChunkCache cache,
        final int chunkX,
        final int chunkZ,
        final FriendlyByteBuf buffer,
        final Map<Heightmap.Types, long[]> heightmaps,
        final Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> blockEntities
    ) {
        Objects.requireNonNull(cache, "cache");
        ApplyContext context = APPLY_CONTEXT.get();
        Session session = context == null ? SESSION_MANAGER.current() : context.session;
        long started = System.nanoTime();
        try {
            return SculkClientChunkCacheAccess.replaceLegacy(
                cache,
                chunkX,
                chunkZ,
                buffer,
                heightmaps,
                blockEntities
            );
        } finally {
            long elapsed = System.nanoTime() - started;
            ApplyContext remaining = APPLY_CONTEXT.get();
            if (remaining != null) {
                APPLY_CONTEXT.remove();
                remaining.close();
                if (remaining.installed && remaining.remainingReads != 0) {
                    remaining.session.incompleteOwnerApplies.increment();
                }
            }
            if (session != null) {
                if (context != null && context.installed && context.remainingReads == 0) {
                    session.preparedOwnerApplyNanos.add(elapsed);
                    session.preparedOwnerApplies.increment();
                } else {
                    session.vanillaOwnerApplyNanos.add(elapsed);
                    session.vanillaOwnerApplies.increment();
                }
            }
        }
    }

    public static LevelChunk replaceWithPacketData(
        final ClientChunkCache cache,
        final int chunkX,
        final int chunkZ,
        final ClientboundLevelChunkPacketData data
    ) {
        Objects.requireNonNull(cache, "cache");
        Objects.requireNonNull(data, "data");
        Session session = SESSION_MANAGER.current();
        long started = System.nanoTime();
        ApplyContext context = null;
        try {
            return SculkClientChunkCacheAccess.replacePacketData(cache, chunkX, chunkZ, data);
        } finally {
            long elapsed = System.nanoTime() - started;
            ApplyContext remaining = APPLY_CONTEXT.get();
            if (remaining != null) {
                context = remaining;
                APPLY_CONTEXT.remove();
                remaining.close();
                if (remaining.installed && remaining.remainingReads != 0) {
                    remaining.session.incompleteOwnerApplies.increment();
                }
            }
            if (session != null) {
                if (context != null && context.installed && context.remainingReads == 0) {
                    session.preparedOwnerApplyNanos.add(elapsed);
                    session.preparedOwnerApplies.increment();
                } else {
                    session.vanillaOwnerApplyNanos.add(elapsed);
                    session.vanillaOwnerApplies.increment();
                }
            }
        }
    }

    public static void clearAndInstallPrepared(final LevelChunk chunk) {
        Objects.requireNonNull(chunk, "chunk");
        chunk.clearAllBlockEntities();
        ApplyContext context = APPLY_CONTEXT.get();
        if (context == null) {
            return;
        }

        LevelChunkSection[] target = chunk.getSections();
        LevelChunkSection[] prepared = context.claim.value().sections;
        if (target.length != prepared.length) {
            APPLY_CONTEXT.remove();
            context.close();
            context.session.sectionCountMismatches.increment();
            return;
        }

        boolean committed = SESSION_MANAGER.commitIfCurrent(
            context.session,
            () -> System.arraycopy(prepared, 0, target, 0, target.length)
        );
        if (!committed) {
            APPLY_CONTEXT.remove();
            context.close();
            context.session.staleOwnerApplies.increment();
            return;
        }
        context.installed = true;
        context.remainingReads = target.length;
        context.close();
        if (target.length == 0) {
            APPLY_CONTEXT.remove();
        }
    }

    public static void readOrUsePrepared(
        final LevelChunkSection section,
        final FriendlyByteBuf buffer
    ) {
        ApplyContext context = APPLY_CONTEXT.get();
        if (context == null || !context.installed) {
            section.read(buffer);
            return;
        }

        PreparedSections prepared = context.claim.value();
        int boundaryIndex = context.nextBoundaryIndex++;
        if (boundaryIndex >= prepared.sectionEndOffsets.length) {
            APPLY_CONTEXT.remove();
            context.session.incompleteOwnerApplies.increment();
            throw new IllegalStateException("Prepared section buffer boundary count was exhausted");
        }
        int targetReaderIndex = Math.addExact(
            context.ownerBufferStartIndex,
            prepared.sectionEndOffsets[boundaryIndex]
        );
        if (targetReaderIndex < buffer.readerIndex()) {
            APPLY_CONTEXT.remove();
            context.session.incompleteOwnerApplies.increment();
            throw new IllegalStateException("Prepared section buffer boundary moved backwards");
        }
        buffer.readerIndex(targetReaderIndex);
        context.remainingReads--;
        if (context.remainingReads < 0) {
            APPLY_CONTEXT.remove();
            context.session.incompleteOwnerApplies.increment();
            throw new IllegalStateException("Prepared section application exceeded the target section count");
        }
        if (context.remainingReads == 0) {
            APPLY_CONTEXT.remove();
        }
    }

    public static void stopCurrentSession() {
        Throwable failure = null;
        try {
            SESSION_MANAGER.stopCurrent();
        } catch (RuntimeException | Error exception) {
            failure = exception;
        } finally {
            ApplyContext context = APPLY_CONTEXT.get();
            if (context != null) {
                APPLY_CONTEXT.remove();
                try {
                    context.close();
                } catch (RuntimeException | Error cleanupFailure) {
                    if (failure == null) {
                        throw cleanupFailure;
                    }
                    failure.addSuppressed(cleanupFailure);
                }
            }
        }
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure instanceof RuntimeException runtimeException) {
            throw runtimeException;
        }
    }

    private static Session sessionFor(final ClientPacketListener listener) {
        return SESSION_MANAGER.acquire(listener, generation -> {
            RegistryAccess registryAccess = listener.registryAccess();
            return new Session(
                generation,
                listener,
                PalettedContainerFactory.create(registryAccess)
            );
        });
    }

    private static final class Session
        implements SculkClientChunkDecodeSessionManager.ManagedSession<ClientPacketListener> {
        private final long id;
        private final ClientPacketListener listener;
        private final PalettedContainerFactory palettedContainerFactory;
        private final int workers;
        private final long memoryBudgetBytes;
        private final SculkBoundedPreparationRegistry<
            ClientboundLevelChunkPacketData,
            PreparedSections
        > registry;
        private final ThreadPoolExecutor executor;
        private final LongAdder payloadBytes = new LongAdder();
        private final LongAdder decodedSections = new LongAdder();
        private final LongAdder decodeAttempts = new LongAdder();
        private final LongAdder decodeNanos = new LongAdder();
        private final LongAdder decodeCancellations = new LongAdder();
        private final LongAdder decodeFailures = new LongAdder();
        private final LongAdder executorRejections = new LongAdder();
        private final LongAdder heapPressureFallbacks = new LongAdder();
        private final LongAdder preparedOwnerApplies = new LongAdder();
        private final LongAdder preparedOwnerApplyNanos = new LongAdder();
        private final LongAdder vanillaOwnerApplies = new LongAdder();
        private final LongAdder vanillaOwnerApplyNanos = new LongAdder();
        private final LongAdder sectionCountMismatches = new LongAdder();
        private final LongAdder incompleteOwnerApplies = new LongAdder();
        private final LongAdder contextResets = new LongAdder();
        private final LongAdder staleOwnerApplies = new LongAdder();
        private final LongAdder circuitTrips = new LongAdder();
        private final SculkRollingFailureCircuitBreaker failureCircuit = new SculkRollingFailureCircuitBreaker(
            SculkClientChunkDecodePolicy.failureWindowAttempts(),
            SculkClientChunkDecodePolicy.failureThreshold()
        );
        private final SculkClientChunkDecodeFailureState failureState =
            new SculkClientChunkDecodeFailureState();

        private Session(
            final long id,
            final ClientPacketListener listener,
            final PalettedContainerFactory palettedContainerFactory
        ) {
            this.id = id;
            this.listener = listener;
            this.palettedContainerFactory = palettedContainerFactory;
            this.workers = SculkClientChunkDecodePolicy.workerCount(
                Runtime.getRuntime().availableProcessors()
            );
            this.memoryBudgetBytes = SculkClientChunkDecodePolicy.memoryBudgetBytes(
                Runtime.getRuntime().maxMemory()
            );
            this.registry = new SculkBoundedPreparationRegistry<>(
                SculkClientChunkDecodePolicy.maximumInFlight(this.workers),
                this.memoryBudgetBytes
            );
            this.executor = new ThreadPoolExecutor(
                this.workers,
                this.workers,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(
                    SculkClientChunkDecodePolicy.executorQueueCapacity(this.workers)
                ),
                new DecodeThreadFactory(id),
                new ThreadPoolExecutor.AbortPolicy()
            );
            SculkClientDiagnostics.info(
                "CLIENT_CHUNK_DECODE_SESSION_ACTIVE",
                "client-chunk-decode",
                SculkClientRuntimeBootstrap.context().minecraftVersion(),
                "client",
                Long.toString(id),
                "Client chunk decode session started",
                "workers",
                Integer.toString(this.workers),
                "maxInFlight",
                Integer.toString(SculkClientChunkDecodePolicy.maximumInFlight(this.workers)),
                "memoryBudgetBytes",
                Long.toString(this.memoryBudgetBytes)
            );
        }

        @Override
        public long generation() {
            return this.id;
        }

        @Override
        public boolean belongsTo(final ClientPacketListener candidate) {
            return this.listener == candidate;
        }

        @Override
        public boolean accepting() {
            return this.failureState.accepting();
        }

        private void prepare(final ClientboundLevelChunkPacketData data) {
            if (!this.accepting()) {
                return;
            }

            int readableBytes;
            try {
                readableBytes = data.getReadBuffer().readableBytes();
            } catch (RuntimeException exception) {
                this.decodeFailures.increment();
                return;
            }
            long reservation = SculkClientChunkDecodePolicy.reservationBytes(readableBytes);
            Runtime runtime = Runtime.getRuntime();
            if (!SculkClientChunkDecodePolicy.hasHeapHeadroom(
                runtime.maxMemory(),
                runtime.totalMemory(),
                runtime.freeMemory(),
                reservation
            )) {
                this.heapPressureFallbacks.increment();
                return;
            }
            SculkBoundedPreparationRegistry.Admission<
                ClientboundLevelChunkPacketData,
                PreparedSections
            > admission = this.registry.tryAdmit(data, reservation);
            if (admission == null) {
                return;
            }

            try {
                this.executor.execute(() -> this.decode(admission, data, readableBytes));
            } catch (RejectedExecutionException exception) {
                this.executorRejections.increment();
                this.registry.abandon(admission);
            }
        }

        private void decode(
            final SculkBoundedPreparationRegistry.Admission<
                ClientboundLevelChunkPacketData,
                PreparedSections
            > admission,
            final ClientboundLevelChunkPacketData data,
            final int readableBytes
        ) {
            long started = System.nanoTime();
            this.decodeAttempts.increment();
            try {
                FriendlyByteBuf buffer = data.getReadBuffer();
                List<LevelChunkSection> sections = new ArrayList<>();
                int startReaderIndex = buffer.readerIndex();
                int[] sectionEndOffsets = new int[SculkClientChunkDecodePolicy.maximumSectionCount()];
                while (buffer.isReadable()) {
                    this.requireDecodeActive();
                    if (sections.size() >= SculkClientChunkDecodePolicy.maximumSectionCount()) {
                        throw new IllegalStateException("Chunk packet exceeds the supported section count");
                    }
                    int readerIndex = buffer.readerIndex();
                    LevelChunkSection section = new LevelChunkSection(this.palettedContainerFactory);
                    section.read(buffer);
                    if (buffer.readerIndex() <= readerIndex) {
                        throw new IllegalStateException("Chunk section decoder made no buffer progress");
                    }
                    sections.add(section);
                    sectionEndOffsets[sections.size() - 1] = buffer.readerIndex() - startReaderIndex;
                    this.requireDecodeActive();
                }

                PreparedSections prepared = new PreparedSections(
                    sections.toArray(LevelChunkSection[]::new),
                    Arrays.copyOf(sectionEndOffsets, sections.size())
                );
                this.payloadBytes.add(readableBytes);
                this.decodedSections.add(prepared.sections.length);
                if (this.registry.complete(admission, prepared)) {
                    this.failureCircuit.recordSuccess();
                }
            } catch (CancellationException cancellation) {
                this.decodeCancellations.increment();
                this.registry.abandon(admission);
            } catch (RuntimeException failure) {
                this.handleDecodeFailure(admission, failure, false);
            } catch (Error failure) {
                this.handleDecodeFailure(admission, failure, true);
                throw failure;
            } finally {
                this.decodeNanos.add(System.nanoTime() - started);
            }
        }

        private void handleDecodeFailure(
            final SculkBoundedPreparationRegistry.Admission<
                ClientboundLevelChunkPacketData,
                PreparedSections
            > admission,
            final Throwable failure,
            final boolean fatal
        ) {
            this.decodeFailures.increment();
            this.registry.fail(admission, failure);
            boolean open = fatal
                ? this.failureCircuit.tripImmediately()
                : this.failureCircuit.recordFailure();
            if (this.failureState.record(failure, open)) {
                this.circuitTrips.increment();
                this.registry.close();
                this.executor.shutdownNow();
            }
        }

        private void requireDecodeActive() {
            if (!this.accepting() || Thread.currentThread().isInterrupted()) {
                throw new CancellationException("Client chunk decode session is stopping");
            }
        }

        private SculkBoundedPreparationRegistry.Claim<PreparedSections> claim(
            final ClientboundLevelChunkPacketData data
        ) {
            return this.registry.claim(data);
        }

        @Override
        public void stop() {
            if (!this.failureState.beginStop()) {
                Error fatalFailure = this.failureState.fatalFailure();
                if (fatalFailure != null) {
                    throw fatalFailure;
                }
                return;
            }

            this.registry.close();
            this.executor.shutdownNow();
            boolean terminated = false;
            RuntimeException shutdownFailure = null;
            try {
                terminated = this.executor.awaitTermination(
                    SESSION_STOP_TIMEOUT_SECONDS,
                    TimeUnit.SECONDS
                );
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                shutdownFailure = new IllegalStateException(
                    "Interrupted while stopping the Sculk client chunk decoder",
                    exception
                );
            }
            if (!terminated && shutdownFailure == null) {
                shutdownFailure = new IllegalStateException(
                    "Sculk client chunk decoder workers did not terminate within "
                        + SESSION_STOP_TIMEOUT_SECONDS + " seconds"
                );
            }
            this.failureState.completeStop(shutdownFailure);
            Error fatalFailure = this.failureState.fatalFailure();

            SculkBoundedPreparationRegistry.Snapshot snapshot = this.registry.snapshot();
            SculkRollingFailureCircuitBreaker.Snapshot circuit = this.failureCircuit.snapshot();
            Throwable firstFailure = this.failureState.firstFailure();
            String[] summaryFields = {
                "state", this.failureState.state().name(),
                "firstFailureType", firstFailure == null ? "none" : firstFailure.getClass().getName(),
                "workersTerminated", Boolean.toString(terminated),
                "circuitOpened", Boolean.toString(circuit.open()),
                "circuitFailures", Long.toString(circuit.failureCount()),
                "circuitSamples", Long.toString(circuit.sampleCount()),
                "circuitTrips", Long.toString(this.circuitTrips.sum()),
                "admitted", Long.toString(snapshot.admitted()),
                "prepared", Long.toString(snapshot.completed()),
                "applied", Long.toString(snapshot.claimed()),
                "notReadyFallback", Long.toString(snapshot.notReadyClaims()),
                "capacityFallback", Long.toString(snapshot.capacityRejections()),
                "budgetFallback", Long.toString(snapshot.budgetRejections()),
                "heapPressureFallback", Long.toString(this.heapPressureFallbacks.sum()),
                "executorRejected", Long.toString(this.executorRejections.sum()),
                "decodeCancellations", Long.toString(this.decodeCancellations.sum()),
                "decodeFailures", Long.toString(this.decodeFailures.sum()),
                "sectionCountMismatches", Long.toString(this.sectionCountMismatches.sum()),
                "incompleteOwnerApplies", Long.toString(this.incompleteOwnerApplies.sum()),
                "contextResets", Long.toString(this.contextResets.sum()),
                "staleOwnerApplies", Long.toString(this.staleOwnerApplies.sum()),
                "payloadBytes", Long.toString(this.payloadBytes.sum()),
                "decodedSections", Long.toString(this.decodedSections.sum()),
                "peakReservedBytes", Long.toString(snapshot.peakReservedBytes()),
                "reservedBytes", Long.toString(snapshot.reservedBytes()),
                "decodeAvgNanos", Long.toString(average(this.decodeNanos.sum(), this.decodeAttempts.sum())),
                "preparedOwnerApplyAvgNanos", Long.toString(average(
                    this.preparedOwnerApplyNanos.sum(),
                    this.preparedOwnerApplies.sum()
                )),
                "vanillaOwnerApplyAvgNanos", Long.toString(average(
                    this.vanillaOwnerApplyNanos.sum(),
                    this.vanillaOwnerApplies.sum()
                ))
            };
            Throwable sessionFailure = fatalFailure != null ? fatalFailure : shutdownFailure;
            if (sessionFailure == null) {
                SculkClientDiagnostics.info(
                    "CLIENT_CHUNK_DECODE_SESSION_STOPPED",
                    "client-chunk-decode",
                    SculkClientRuntimeBootstrap.context().minecraftVersion(),
                    "client",
                    Long.toString(this.id),
                    "Client chunk decode session stopped",
                    summaryFields
                );
            } else {
                SculkClientDiagnostics.errorRateLimited(
                    "CLIENT_CHUNK_DECODE_SESSION_FAILED",
                    "client-chunk-decode",
                    SculkClientRuntimeBootstrap.context().minecraftVersion(),
                    "client",
                    Long.toString(this.id),
                    "Client chunk decode session failed during shutdown",
                    sessionFailure,
                    summaryFields
                );
            }
            if (fatalFailure != null) {
                if (shutdownFailure != null) {
                    fatalFailure.addSuppressed(shutdownFailure);
                }
                throw fatalFailure;
            }
            if (shutdownFailure != null) {
                throw shutdownFailure;
            }
        }
    }

    private static final class PreparedSections {
        private final LevelChunkSection[] sections;
        private final int[] sectionEndOffsets;

        private PreparedSections(
            final LevelChunkSection[] sections,
            final int[] sectionEndOffsets
        ) {
            this.sections = sections;
            this.sectionEndOffsets = sectionEndOffsets;
            if (sections.length != sectionEndOffsets.length) {
                throw new IllegalArgumentException("Prepared section boundary count does not match sections");
            }
            int previous = 0;
            for (int sectionEndOffset : sectionEndOffsets) {
                if (sectionEndOffset <= previous) {
                    throw new IllegalArgumentException("Prepared section boundaries must advance");
                }
                previous = sectionEndOffset;
            }
        }
    }

    private static final class ApplyContext implements AutoCloseable {
        private final Session session;
        private final SculkBoundedPreparationRegistry.Claim<PreparedSections> claim;
        private final int ownerBufferStartIndex;
        private boolean installed;
        private int remainingReads;
        private int nextBoundaryIndex;
        private boolean closed;

        private ApplyContext(
            final Session session,
            final SculkBoundedPreparationRegistry.Claim<PreparedSections> claim,
            final int ownerBufferStartIndex
        ) {
            this.session = session;
            this.claim = claim;
            this.ownerBufferStartIndex = ownerBufferStartIndex;
        }

        @Override
        public void close() {
            if (this.closed) {
                return;
            }
            this.closed = true;
            this.claim.close();
        }
    }

    private static final class DecodeThreadFactory implements ThreadFactory {
        private final long sessionId;
        private final AtomicInteger nextWorker = new AtomicInteger();

        private DecodeThreadFactory(final long sessionId) {
            this.sessionId = sessionId;
        }

        @Override
        public Thread newThread(final Runnable task) {
            Thread thread = new Thread(
                task,
                "Sculk-client-chunk-decode-" + this.sessionId + "-" + this.nextWorker.incrementAndGet()
            );
            thread.setDaemon(true);
            return thread;
        }
    }

    private static long average(final long total, final long count) {
        return count == 0L ? 0L : total / count;
    }
}
