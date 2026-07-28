package io.audiobridge.desktop.audio.renderer;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.desktop.audio.buffer.PcmRingBufferMetrics;
import io.audiobridge.desktop.audio.pipeline.AudioPipeline;
import io.audiobridge.protocol.message.AudioPacket;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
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
    private static final int FRAME_BYTES = 4;
    private static final int PERIOD_FRAMES = 480;
    private static final int PERIOD_BYTES = PERIOD_FRAMES * FRAME_BYTES;
    private static final int TOTAL_FRAMES = 100_320;
    private static final int TOTAL_PERIODS = TOTAL_FRAMES / PERIOD_FRAMES;
    private static final int PREBUFFER_PERIODS = 6;

    @Test
    void oneProducerAndRendererPreserveAtLeastOneHundredThousandPatternedFrames() {
        assertTimeoutPreemptively(PROFILE_TIMEOUT, () -> {
            String sessionId = "short-profile";
            String renderThreadName = "audiobridge-render-" + sessionId;
            AudioPipeline pipeline = new AudioPipeline(PcmAudioFormat.DESKTOP_PCM, 19_200);
            ManualClock clock = new ManualClock();
            DeterministicWaitStrategy waitStrategy = new DeterministicWaitStrategy();
            PatternCheckingOutput output = new PatternCheckingOutput(TOTAL_FRAMES);
            AtomicReference<Throwable> rendererFailure = new AtomicReference<>();
            AtomicReference<Throwable> producerFailure = new AtomicReference<>();
            SimulatedAudioRenderer renderer = new SimulatedAudioRenderer(
                    sessionId,
                    pipeline,
                    RendererConfig.stableDefault(),
                    output,
                    JitterSource.none(),
                    clock,
                    waitStrategy,
                    rendererFailure::set
            );
            Thread producer = new Thread(
                    () -> producePeriods(pipeline, clock, waitStrategy, producerFailure),
                    "renderer-profile-producer"
            );

            pipeline.start();
            renderer.start();
            producer.start();
            try {
                assertTrue(output.awaitCompletion(10, TimeUnit.SECONDS));
                producer.join(10_000);
                assertFalse(producer.isAlive());
            } finally {
                producer.interrupt();
                var termination = renderer.stop();
                pipeline.stop();
                producer.join(5_000);
                termination.get(5, TimeUnit.SECONDS);
            }

            RendererMetrics rendererMetrics = renderer.metrics();
            PcmRingBufferMetrics bufferMetrics = pipeline.metrics().buffer();
            long missingFrames = output.lastFrameId() + 1 - output.nonSilenceFrames();
            long explicitlyDroppedFrames = Math.addExact(
                    bufferMetrics.overflowDroppedBytes(),
                    bufferMetrics.contentionDroppedBytes()
            ) / FRAME_BYTES;

            assertAll(
                    () -> assertNull(producerFailure.get()),
                    () -> assertNull(rendererFailure.get()),
                    () -> assertNull(output.validationFailure()),
                    () -> assertEquals(TOTAL_FRAMES, output.nonSilenceFrames()),
                    () -> assertEquals(TOTAL_FRAMES - 1L, output.lastFrameId()),
                    () -> assertTrue(missingFrames <= explicitlyDroppedFrames),
                    () -> assertEquals(PERIOD_BYTES, output.retainedBytes()),
                    () -> assertEquals(19_200, bufferMetrics.capacityBytes()),
                    () -> assertTrue(bufferMetrics.bufferedBytes() <= bufferMetrics.capacityBytes()),
                    () -> assertEquals(RendererState.STOPPED, rendererMetrics.state()),
                    () -> assertFalse(rendererMetrics.threadAlive()),
                    () -> assertTrue(renderer.termination().isDone()),
                    () -> assertFalse(isThreadAlive(renderThreadName))
            );
        });
    }

    private static void producePeriods(
            AudioPipeline pipeline,
            ManualClock clock,
            DeterministicWaitStrategy waitStrategy,
            AtomicReference<Throwable> producerFailure
    ) {
        byte[] period = new byte[PERIOD_BYTES];
        try {
            for(int periodIndex = 0; periodIndex < TOTAL_PERIODS; periodIndex++) {
                waitStrategy.awaitCycleRequest();
                encodePeriod(period, periodIndex * PERIOD_FRAMES);
                pipeline.accept(new AudioPacket(
                        periodIndex,
                        periodIndex * 10_000L,
                        48_000,
                        (byte) 2,
                        (short) 10,
                        period
                ));
                waitStrategy.releaseCycle(clock);
            }
            for(int drainIndex = 0; drainIndex < PREBUFFER_PERIODS - 1; drainIndex++) {
                waitStrategy.awaitCycleRequest();
                waitStrategy.releaseCycle(clock);
            }
        } catch(Throwable failure) {
            producerFailure.set(failure);
        }
    }

    private static void encodePeriod(byte[] period, int firstFrameId) {
        for(int frameOffset = 0; frameOffset < PERIOD_FRAMES; frameOffset++) {
            int frameId = firstFrameId + frameOffset;
            int byteOffset = frameOffset * FRAME_BYTES;
            byte low = (byte) frameId;
            byte middle = (byte) (frameId >>> 8);
            byte high = (byte) (frameId >>> 16);
            period[byteOffset] = low;
            period[byteOffset + 1] = middle;
            period[byteOffset + 2] = high;
            period[byteOffset + 3] = checksum(low, middle, high);
        }
    }

    private static byte checksum(byte low, byte middle, byte high) {
        return (byte) (low ^ middle ^ high ^ 0xA5);
    }

    private static boolean isThreadAlive(String threadName) {
        return Thread.getAllStackTraces().keySet().stream()
                .anyMatch(thread -> thread.isAlive() && threadName.equals(thread.getName()));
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

    private static final class DeterministicWaitStrategy implements RenderWaitStrategy {
        private final Semaphore cycleRequests = new Semaphore(0);
        private final Semaphore cycleReleases = new Semaphore(0);
        private final AtomicLong deadlineNanos = new AtomicLong();

        @Override
        public void awaitUntil(
                long requestedDeadlineNanos,
                RendererClock ignored,
                BooleanSupplier stopRequested
        ) {
            deadlineNanos.set(requestedDeadlineNanos);
            cycleRequests.release();
            try {
                cycleReleases.acquire();
            } catch(InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        private void awaitCycleRequest() throws InterruptedException {
            cycleRequests.acquire();
        }

        private void releaseCycle(ManualClock clock) {
            clock.set(deadlineNanos.get());
            cycleReleases.release();
        }
    }

    private static final class PatternCheckingOutput implements PcmOutput {
        private final byte[] retainedPeriod = new byte[PERIOD_BYTES];
        private final long expectedFrames;
        private final Semaphore complete = new Semaphore(0);
        private final AtomicReference<Throwable> validationFailure = new AtomicReference<>();
        private long nonSilenceFrames;
        private long lastFrameId = -1;

        private PatternCheckingOutput(long expectedFrames) {
            this.expectedFrames = expectedFrames;
        }

        @Override
        public void write(byte[] pcm, int offset, int length) {
            try {
                if(offset % FRAME_BYTES != 0 || length != PERIOD_BYTES) {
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
                if(nonSilenceFrames >= expectedFrames) {
                    complete.release();
                }
            } catch(Throwable failure) {
                validationFailure.compareAndSet(null, failure);
                complete.release();
            }
        }

        private boolean awaitCompletion(long timeout, TimeUnit unit) throws InterruptedException {
            return complete.tryAcquire(timeout, unit);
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
