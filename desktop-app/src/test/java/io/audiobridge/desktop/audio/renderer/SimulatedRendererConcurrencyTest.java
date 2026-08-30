package io.audiobridge.desktop.audio.renderer;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.desktop.audio.buffer.PcmRingBufferMetrics;
import io.audiobridge.desktop.audio.pipeline.AudioPipeline;
import io.audiobridge.protocol.message.AudioPacket;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimulatedRendererConcurrencyTest {
    private static final Duration PROFILE_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration PROFILE_BUDGET = Duration.ofSeconds(10);
    private static final int FRAME_BYTES = 4;
    private static final int RENDER_PERIOD_FRAMES = 480;
    private static final int RENDER_PERIOD_BYTES = RENDER_PERIOD_FRAMES * FRAME_BYTES;
    private static final int PACKET_FRAMES = 960;
    private static final int PACKET_BYTES = PACKET_FRAMES * FRAME_BYTES;
    private static final int ACTIVE_PHASES = 105;
    private static final int PERIODS_PER_ACTIVE_PHASE = 2;
    private static final int DRAIN_PHASES = 10;
    private static final int TOTAL_FRAMES =
            ACTIVE_PHASES * PERIODS_PER_ACTIVE_PHASE * PACKET_FRAMES;
    private static final long MAXIMUM_JITTER_NANOS = 500_000L;

    @Test
    void concurrentProducerAndRendererPreserveFramesWhileAllowingAccountedLoss() {
        assertTimeoutPreemptively(PROFILE_TIMEOUT, () -> runProfile());
    }

    private static void runProfile() throws Throwable {
        String sessionId = "short-profile";
        String renderThreadName = "audiobridge-render-" + sessionId;
        ProfileDeadline deadline = ProfileDeadline.after(PROFILE_BUDGET);
        AudioPipeline pipeline = new AudioPipeline(PcmAudioFormat.DESKTOP_PCM, 19_200);
        ManualClock clock = new ManualClock();
        ConcurrentPhaseCoordinator coordinator = new ConcurrentPhaseCoordinator(deadline);
        PatternCheckingOutput output = new PatternCheckingOutput(deadline);
        DeterministicBoundedJitter jitter =
                new DeterministicBoundedJitter(MAXIMUM_JITTER_NANOS);
        AtomicReference<Throwable> rendererFailure = new AtomicReference<>();
        AtomicReference<Throwable> producerFailure = new AtomicReference<>();
        AtomicLong producedFrames = new AtomicLong();
        SimulatedAudioRenderer renderer = new SimulatedAudioRenderer(
                sessionId,
                pipeline,
                RendererConfig.stableDefault(),
                output,
                jitter,
                clock,
                coordinator,
                rendererFailure::set
        );
        Thread producer = new Thread(
                () -> produceConcurrentPeriods(
                        pipeline,
                        coordinator,
                        output,
                        producedFrames,
                        producerFailure
                ),
                "renderer-profile-producer"
        );

        Throwable executionFailure = null;
        try {
            pipeline.start();
            renderer.start();
            producer.start();
            joinWithinBudget(producer, deadline);
            if(producer.isAlive()) {
                throw new AssertionError("Short-profile producer did not finish");
            }
        } catch(Throwable failure) {
            executionFailure = failure;
        }

        Throwable cleanupFailure = cleanup(
                producer,
                renderer,
                pipeline,
                deadline
        );
        if(executionFailure != null) {
            if(cleanupFailure != null && cleanupFailure != executionFailure) {
                executionFailure.addSuppressed(cleanupFailure);
            }
            throw executionFailure;
        }
        if(cleanupFailure != null) {
            throw cleanupFailure;
        }

        RendererMetrics rendererMetrics = renderer.metrics();
        PcmRingBufferMetrics bufferMetrics = pipeline.metrics().buffer();
        long droppedBytes = Math.addExact(
                bufferMetrics.overflowDroppedBytes(),
                bufferMetrics.contentionDroppedBytes()
        );
        long missingFrames = producedFrames.get() - output.nonSilenceFrames();
        long accountedMissingFrames = Math.addExact(
                droppedBytes,
                bufferMetrics.bufferedBytes()
        ) / FRAME_BYTES;
        System.out.printf(
                Locale.ROOT,
                "short-renderer-profile produced.frames=%d output.frames=%d "
                        + "overflow.dropped.bytes=%d contention.dropped.bytes=%d "
                        + "final.buffered.bytes=%d concurrent.phases=%d%n",
                producedFrames.get(),
                output.nonSilenceFrames(),
                bufferMetrics.overflowDroppedBytes(),
                bufferMetrics.contentionDroppedBytes(),
                bufferMetrics.bufferedBytes(),
                coordinator.concurrentPhaseCount()
        );

        assertAll(
                () -> assertNull(producerFailure.get()),
                () -> assertNull(rendererFailure.get()),
                () -> assertNull(output.validationFailure()),
                () -> assertEquals(TOTAL_FRAMES, producedFrames.get()),
                () -> assertTrue(producedFrames.get() >= 100_000),
                () -> assertEquals(
                        ACTIVE_PHASES + DRAIN_PHASES,
                        coordinator.concurrentPhaseCount()
                ),
                () -> assertTrue(jitter.callCount() >= coordinator.concurrentPhaseCount()),
                () -> assertTrue(jitter.maximumObservedNanos() > 0),
                () -> assertTrue(jitter.maximumObservedNanos() <= MAXIMUM_JITTER_NANOS),
                () -> assertTrue(droppedBytes > 0),
                () -> assertEquals(missingFrames, accountedMissingFrames),
                () -> assertEquals(0, bufferMetrics.bufferedBytes()),
                () -> assertTrue(output.nonSilenceFrames() > 0),
                () -> assertTrue(output.lastFrameId() < producedFrames.get()),
                () -> assertEquals(RENDER_PERIOD_BYTES, output.retainedBytes()),
                () -> assertEquals(19_200, bufferMetrics.capacityBytes()),
                () -> assertTrue(bufferMetrics.bufferedBytes() <= bufferMetrics.capacityBytes()),
                () -> assertEquals(RendererState.STOPPED, rendererMetrics.state()),
                () -> assertFalse(rendererMetrics.threadAlive()),
                () -> assertTrue(renderer.termination().isDone()),
                () -> assertFalse(isThreadAlive(renderThreadName))
        );
    }

    private static void produceConcurrentPeriods(
            AudioPipeline pipeline,
            ConcurrentPhaseCoordinator coordinator,
            PatternCheckingOutput output,
            AtomicLong producedFrames,
            AtomicReference<Throwable> producerFailure
    ) {
        byte[] packet = new byte[PACKET_BYTES];
        long sequence = 0;
        try {
            for(int phase = 0; phase < ACTIVE_PHASES; phase++) {
                coordinator.beginProducerPhase();
                for(int write = 0; write < PERIODS_PER_ACTIVE_PHASE; write++) {
                    encodePacket(packet, producedFrames.get());
                    pipeline.accept(new AudioPacket(
                            sequence,
                            sequence * 20_000L,
                            48_000,
                            (byte) 2,
                            (short) 20,
                            packet
                    ));
                    producedFrames.addAndGet(PACKET_FRAMES);
                    sequence++;
                }
                output.awaitRenderedPhase();
            }
            for(int phase = 0; phase < DRAIN_PHASES; phase++) {
                coordinator.beginProducerPhase();
                output.awaitRenderedPhase();
            }
        } catch(Throwable failure) {
            producerFailure.set(failure);
        }
    }

    private static Throwable cleanup(
            Thread producer,
            SimulatedAudioRenderer renderer,
            AudioPipeline pipeline,
            ProfileDeadline deadline
    ) {
        Throwable failure = null;
        boolean interrupted = false;
        producer.interrupt();

        CompletableFuture<Void> termination = null;
        try {
            termination = renderer.stop();
        } catch(Throwable stopFailure) {
            failure = appendFailure(failure, stopFailure);
        }
        try {
            pipeline.stop();
        } catch(Throwable stopFailure) {
            failure = appendFailure(failure, stopFailure);
        }
        try {
            joinWithinBudget(producer, deadline);
            if(producer.isAlive()) {
                failure = appendFailure(
                        failure,
                        new AssertionError("Producer survived short-profile cleanup")
                );
            }
        } catch(InterruptedException interruptedFailure) {
            interrupted = true;
            failure = appendFailure(failure, interruptedFailure);
        }
        if(termination != null) {
            try {
                termination.get(deadline.remainingOrOneNanosecond(), TimeUnit.NANOSECONDS);
            } catch(InterruptedException interruptedFailure) {
                interrupted = true;
                failure = appendFailure(failure, interruptedFailure);
            } catch(Throwable terminationFailure) {
                failure = appendFailure(failure, terminationFailure);
            }
        }
        if(interrupted) {
            Thread.currentThread().interrupt();
        }
        return failure;
    }

    private static Throwable appendFailure(Throwable aggregate, Throwable additional) {
        if(aggregate == null) {
            return additional;
        }
        if(aggregate != additional) {
            aggregate.addSuppressed(additional);
        }
        return aggregate;
    }

    private static void joinWithinBudget(Thread thread, ProfileDeadline deadline)
            throws InterruptedException {
        long remainingNanos = deadline.remainingOrOneNanosecond();
        thread.join(Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
    }

    private static void encodePacket(byte[] packet, long firstFrameId) {
        for(int frameOffset = 0; frameOffset < PACKET_FRAMES; frameOffset++) {
            int frameId = Math.toIntExact(firstFrameId + frameOffset);
            int byteOffset = frameOffset * FRAME_BYTES;
            byte low = (byte) frameId;
            byte middle = (byte) (frameId >>> 8);
            byte high = (byte) (frameId >>> 16);
            packet[byteOffset] = low;
            packet[byteOffset + 1] = middle;
            packet[byteOffset + 2] = high;
            packet[byteOffset + 3] = checksum(low, middle, high);
        }
    }

    private static byte checksum(byte low, byte middle, byte high) {
        return (byte) (low ^ middle ^ high ^ 0xA5);
    }

    private static boolean isThreadAlive(String threadName) {
        return Thread.getAllStackTraces().keySet().stream()
                .anyMatch(thread -> thread.isAlive() && threadName.equals(thread.getName()));
    }

    private static final class ProfileDeadline {
        private final long deadlineNanos;

        private ProfileDeadline(long deadlineNanos) {
            this.deadlineNanos = deadlineNanos;
        }

        private static ProfileDeadline after(Duration budget) {
            return new ProfileDeadline(Math.addExact(System.nanoTime(), budget.toNanos()));
        }

        private long remainingOrOneNanosecond() {
            return Math.max(1L, deadlineNanos - System.nanoTime());
        }
    }

    private static final class ManualClock implements RendererClock {
        private final AtomicLong nowNanos = new AtomicLong();

        @Override
        public long nanoTime() {
            return nowNanos.get();
        }

        private void set(long value) {
            nowNanos.set(value);
        }
    }

    private static final class ConcurrentPhaseCoordinator implements RenderWaitStrategy {
        private final ProfileDeadline deadline;
        private final AtomicLong concurrentPhaseCount = new AtomicLong();
        private final CyclicBarrier phaseStart = new CyclicBarrier(
                2,
                concurrentPhaseCount::incrementAndGet
        );

        private ConcurrentPhaseCoordinator(ProfileDeadline deadline) {
            this.deadline = deadline;
        }

        @Override
        public void awaitUntil(
                long deadlineNanos,
                RendererClock clock,
                BooleanSupplier stopRequested
        ) {
            try {
                phaseStart.await(
                        deadline.remainingOrOneNanosecond(),
                        TimeUnit.NANOSECONDS
                );
                ((ManualClock) clock).set(deadlineNanos);
            } catch(InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch(BrokenBarrierException | TimeoutException phaseFailure) {
                if(!stopRequested.getAsBoolean()) {
                    throw new IllegalStateException("Renderer phase did not start", phaseFailure);
                }
            }
        }

        private void beginProducerPhase()
                throws InterruptedException, BrokenBarrierException, TimeoutException {
            phaseStart.await(
                    deadline.remainingOrOneNanosecond(),
                    TimeUnit.NANOSECONDS
            );
        }

        private long concurrentPhaseCount() {
            return concurrentPhaseCount.get();
        }
    }

    private static final class DeterministicBoundedJitter implements JitterSource {
        private final long upperBoundExclusive;
        private final AtomicLong callCount = new AtomicLong();
        private final AtomicLong maximumObservedNanos = new AtomicLong();

        private DeterministicBoundedJitter(long maximumJitterNanos) {
            upperBoundExclusive = Math.addExact(maximumJitterNanos, 1L);
        }

        @Override
        public long delayNanos(long cycleIndex) {
            long delayNanos = Math.floorMod(
                    Math.addExact(Math.multiplyExact(cycleIndex, 104_729L), 17L),
                    upperBoundExclusive
            );
            callCount.incrementAndGet();
            maximumObservedNanos.accumulateAndGet(delayNanos, Math::max);
            return delayNanos;
        }

        private long callCount() {
            return callCount.get();
        }

        private long maximumObservedNanos() {
            return maximumObservedNanos.get();
        }
    }

    private static final class PatternCheckingOutput implements PcmOutput {
        private final byte[] retainedPeriod = new byte[RENDER_PERIOD_BYTES];
        private final ProfileDeadline deadline;
        private final Semaphore renderedPhases = new Semaphore(0);
        private final AtomicReference<Throwable> validationFailure = new AtomicReference<>();
        private long nonSilenceFrames;
        private long lastFrameId = -1;

        private PatternCheckingOutput(ProfileDeadline deadline) {
            this.deadline = deadline;
        }

        @Override
        public void write(byte[] pcm, int offset, int length) {
            try {
                if(offset % FRAME_BYTES != 0 || length != RENDER_PERIOD_BYTES) {
                    throw new AssertionError("Output period is not exactly frame-aligned");
                }
                System.arraycopy(pcm, offset, retainedPeriod, 0, length);
                for(int byteOffset = offset; byteOffset < offset + length; byteOffset += FRAME_BYTES) {
                    int low = Byte.toUnsignedInt(pcm[byteOffset]);
                    int middle = Byte.toUnsignedInt(pcm[byteOffset + 1]);
                    int high = Byte.toUnsignedInt(pcm[byteOffset + 2]);
                    int actualChecksum = Byte.toUnsignedInt(pcm[byteOffset + 3]);
                    if((low | middle | high | actualChecksum) == 0) {
                        continue;
                    }
                    int expectedChecksum = Byte.toUnsignedInt(checksum(
                            pcm[byteOffset],
                            pcm[byteOffset + 1],
                            pcm[byteOffset + 2]
                    ));
                    if(actualChecksum != expectedChecksum) {
                        throw new AssertionError("Torn PCM frame checksum at output byte " + byteOffset);
                    }
                    long frameId = low | ((long) middle << 8) | ((long) high << 16);
                    if(frameId <= lastFrameId) {
                        throw new AssertionError(
                                "Non-silence frame IDs are not strictly increasing: "
                                        + lastFrameId + " then " + frameId
                        );
                    }
                    lastFrameId = frameId;
                    nonSilenceFrames++;
                }
            } catch(Throwable failure) {
                validationFailure.compareAndSet(null, failure);
            } finally {
                renderedPhases.release();
            }
        }

        private void awaitRenderedPhase() throws InterruptedException {
            if(!renderedPhases.tryAcquire(
                    deadline.remainingOrOneNanosecond(),
                    TimeUnit.NANOSECONDS
            )) {
                throw new AssertionError("Renderer did not complete the concurrent phase");
            }
            Throwable failure = validationFailure.get();
            if(failure != null) {
                throw new AssertionError("Renderer output validation failed", failure);
            }
        }

        private Throwable validationFailure() {
            return validationFailure.get();
        }

        private long nonSilenceFrames() {
            return nonSilenceFrames;
        }

        private long lastFrameId() {
            return lastFrameId;
        }

        private int retainedBytes() {
            return retainedPeriod.length;
        }
    }
}
