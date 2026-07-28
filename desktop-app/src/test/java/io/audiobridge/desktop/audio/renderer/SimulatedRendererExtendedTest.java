package io.audiobridge.desktop.audio.renderer;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.desktop.audio.buffer.PcmRingBufferMetrics;
import io.audiobridge.desktop.audio.pipeline.AudioPipeline;
import io.audiobridge.protocol.message.AudioPacket;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.ThreadMXBean;
import java.time.Duration;
import java.util.Arrays;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimulatedRendererExtendedTest {
    private static final int FRAME_BYTES = 4;
    private static final int PERIOD_FRAMES = 480;
    private static final int PERIOD_BYTES = PERIOD_FRAMES * FRAME_BYTES;
    private static final long PERIOD_NANOS = 10_000_000L;
    private static final int SAMPLE_COUNT = 12;
    private static final int WARMUP_SAMPLE_COUNT = 2;
    private static final long RETAINED_GROWTH_BYTES = 16L * 1024 * 1024;
    private static final long FRAME_ID_RANGE = 1L << 24;

    @Test
    void retainedGrowthDetectionRequiresEveryStrictThreshold() {
        long mebibyte = 1_048_576L;

        assertAll(
                () -> assertFalse(hasSustainedRetainedGrowth(new long[]{
                        1, 2, 64 * mebibyte, 68 * mebibyte, 72 * mebibyte,
                        76 * mebibyte, 80 * mebibyte, 84 * mebibyte, 90 * mebibyte
                })),
                () -> assertFalse(hasSustainedRetainedGrowth(new long[]{
                        1, 2, 64 * mebibyte, 70 * mebibyte, 75 * mebibyte,
                        80 * mebibyte, 79 * mebibyte, 82 * mebibyte,
                        85 * mebibyte, 90 * mebibyte
                })),
                () -> assertFalse(hasSustainedRetainedGrowth(new long[]{
                        1, 2, 64 * mebibyte, 65 * mebibyte, 67 * mebibyte,
                        69 * mebibyte, 72 * mebibyte, 75 * mebibyte,
                        78 * mebibyte, 80 * mebibyte
                })),
                () -> assertFalse(hasSustainedRetainedGrowth(new long[]{
                        1, 2, 100 * mebibyte, 102 * mebibyte, 105 * mebibyte,
                        108 * mebibyte, 111 * mebibyte, 114 * mebibyte,
                        117 * mebibyte, 120 * mebibyte
                })),
                () -> assertTrue(hasSustainedRetainedGrowth(new long[]{
                        1, 2, 64 * mebibyte, 65 * mebibyte, 68 * mebibyte,
                        71 * mebibyte, 74 * mebibyte, 77 * mebibyte,
                        80 * mebibyte, 81 * mebibyte
                }))
        );
    }

    @Test
    void sampleDeadlineOffsetsAvoidOverflowAtLongBoundary() {
        assertAll(
                () -> assertEquals(
                        768_614_336_404_564_650L,
                        sampleOffsetNanos(Long.MAX_VALUE, 1, 12)
                ),
                () -> assertEquals(
                        4_611_686_018_427_387_903L,
                        sampleOffsetNanos(Long.MAX_VALUE, 6, 12)
                ),
                () -> assertEquals(
                        8_454_757_700_450_211_156L,
                        sampleOffsetNanos(Long.MAX_VALUE, 11, 12)
                ),
                () -> assertEquals(
                        Long.MAX_VALUE,
                        sampleOffsetNanos(Long.MAX_VALUE, 12, 12)
                )
        );
    }

    @Test
    @Tag("extended")
    void productionTimingRemainsBoundedForConfiguredDuration() {
        long durationMinutes = configuredDurationMinutes();
        assertTimeoutPreemptively(
                Duration.ofMinutes(durationMinutes).plusSeconds(30),
                () -> runProfile(Duration.ofMinutes(durationMinutes))
        );
    }

    private static void runProfile(Duration duration) throws Exception {
        String sessionId = "extended-profile";
        String renderThreadName = "audiobridge-render-" + sessionId;
        AudioPipeline pipeline = new AudioPipeline(PcmAudioFormat.DESKTOP_PCM, 19_200);
        AtomicReference<Throwable> rendererFailure = new AtomicReference<>();
        AtomicReference<Throwable> producerFailure = new AtomicReference<>();
        AtomicBoolean producerRunning = new AtomicBoolean(true);
        AtomicLong producedFrames = new AtomicLong();
        PatternValidatingOutput output = new PatternValidatingOutput();
        SimulatedAudioRenderer renderer = new SimulatedAudioRenderer(
                sessionId,
                pipeline,
                RendererConfig.stableDefault(),
                output,
                new SeededBoundedJitter(0xA0D10B12D6EL, 500_000L),
                rendererFailure::set
        );
        Thread producer = new Thread(
                () -> produceAtPcmCadence(
                        pipeline,
                        producerRunning,
                        producedFrames,
                        producerFailure
                ),
                "renderer-extended-producer"
        );
        MemoryMXBean memoryMxBean = ManagementFactory.getMemoryMXBean();
        ThreadMXBean threadMxBean = ManagementFactory.getThreadMXBean();
        long[] usedHeapSamples = new long[SAMPLE_COUNT];
        long initialUsedHeapBytes = memoryMxBean.getHeapMemoryUsage().getUsed();
        int initialThreadCount = threadMxBean.getThreadCount();
        long startedAtNanos = System.nanoTime();

        try {
            pipeline.start();
            renderer.start();
            producer.start();
            long durationNanos = duration.toNanos();
            for(int sampleIndex = 1; sampleIndex <= SAMPLE_COUNT; sampleIndex++) {
                long sampleDeadline = Math.addExact(
                        startedAtNanos,
                        sampleOffsetNanos(durationNanos, sampleIndex, SAMPLE_COUNT)
                );
                parkUntil(sampleDeadline);
                usedHeapSamples[sampleIndex - 1] =
                        memoryMxBean.getHeapMemoryUsage().getUsed();
                if(rendererFailure.get() != null || producerFailure.get() != null
                        || output.validationFailure() != null) {
                    throw new AssertionError("Extended renderer profile failed before completion");
                }
            }
        } finally {
            producerRunning.set(false);
            producer.interrupt();
            var termination = renderer.stop();
            pipeline.stop();
            producer.join(10_000);
            termination.get(10, TimeUnit.SECONDS);
        }

        long stoppedAtNanos = System.nanoTime();
        long finalUsedHeapBytes = memoryMxBean.getHeapMemoryUsage().getUsed();
        int finalThreadCount = threadMxBean.getThreadCount();
        RendererMetrics rendererMetrics = renderer.metrics();
        PcmRingBufferMetrics bufferMetrics = pipeline.metrics().buffer();
        RendererBenchmarkReport report = new RendererBenchmarkReport(
                stoppedAtNanos - startedAtNanos,
                rendererMetrics,
                pipeline.metrics(),
                initialUsedHeapBytes,
                finalUsedHeapBytes,
                Arrays.stream(usedHeapSamples).boxed().toList(),
                initialThreadCount,
                finalThreadCount
        );
        System.out.println(report.format());

        long missingFrames = producedFrames.get() - output.nonSilenceFrames();
        long accountedFrames = (
                bufferMetrics.overflowDroppedBytes()
                        + bufferMetrics.contentionDroppedBytes()
                        + bufferMetrics.bufferedBytes()
        ) / FRAME_BYTES;

        assertAll(
                () -> assertNull(producerFailure.get()),
                () -> assertNull(rendererFailure.get()),
                () -> assertNull(output.validationFailure()),
                () -> assertFalse(producer.isAlive()),
                () -> assertEquals(RendererState.STOPPED, rendererMetrics.state()),
                () -> assertFalse(rendererMetrics.threadAlive()),
                () -> assertTrue(renderer.termination().isDone()),
                () -> assertFalse(isThreadAlive(renderThreadName)),
                () -> assertEquals(19_200, bufferMetrics.capacityBytes()),
                () -> assertTrue(bufferMetrics.bufferedBytes() <= bufferMetrics.capacityBytes()),
                () -> assertEquals(missingFrames, accountedFrames),
                () -> assertFalse(hasSustainedRetainedGrowth(usedHeapSamples)),
                () -> assertTrue(stoppedAtNanos - startedAtNanos >= duration.toNanos())
        );
    }

    private static long configuredDurationMinutes() {
        long durationMinutes = Long.parseLong(
                System.getProperty("audiobridge.extendedDurationMinutes", "30")
        );
        if(durationMinutes <= 0) {
            throw new IllegalArgumentException(
                    "Extended duration minutes must be positive: " + durationMinutes
            );
        }
        return durationMinutes;
    }

    private static boolean hasSustainedRetainedGrowth(long[] samples) {
        int postWarmupSamples = samples.length - WARMUP_SAMPLE_COUNT;
        if(postWarmupSamples < 8) {
            return false;
        }
        for(int index = WARMUP_SAMPLE_COUNT + 1; index < samples.length; index++) {
            if(samples[index] <= samples[index - 1]) {
                return false;
            }
        }
        long first = samples[WARMUP_SAMPLE_COUNT];
        long growth = samples[samples.length - 1] - first;
        return growth > RETAINED_GROWTH_BYTES && growth > first / 4;
    }

    private static long sampleOffsetNanos(
            long durationNanos,
            int sampleIndex,
            int sampleCount
    ) {
        long wholeSampleNanos = durationNanos / sampleCount;
        long remainderNanos = durationNanos % sampleCount;
        return Math.addExact(
                Math.multiplyExact(wholeSampleNanos, sampleIndex),
                Math.multiplyExact(remainderNanos, (long) sampleIndex) / sampleCount
        );
    }

    private static void produceAtPcmCadence(
            AudioPipeline pipeline,
            AtomicBoolean running,
            AtomicLong producedFrames,
            AtomicReference<Throwable> failure
    ) {
        byte[] period = new byte[PERIOD_BYTES];
        long sequence = 0;
        long nextDeadlineNanos = System.nanoTime();
        try {
            while(running.get() && !Thread.currentThread().isInterrupted()) {
                encodePeriod(period, producedFrames.get());
                pipeline.accept(new AudioPacket(
                        sequence,
                        sequence * 10_000L,
                        48_000,
                        (byte) 2,
                        (short) 10,
                        period
                ));
                producedFrames.addAndGet(PERIOD_FRAMES);
                sequence++;
                nextDeadlineNanos = Math.addExact(nextDeadlineNanos, PERIOD_NANOS);
                long nowNanos = System.nanoTime();
                if(nowNanos - nextDeadlineNanos >= PERIOD_NANOS) {
                    nextDeadlineNanos = Math.addExact(nowNanos, PERIOD_NANOS);
                }
                parkUntil(nextDeadlineNanos);
            }
        } catch(Throwable unexpected) {
            if(running.get()) {
                failure.set(unexpected);
            }
        }
    }

    private static void encodePeriod(byte[] period, long firstFrameId) {
        for(int frameOffset = 0; frameOffset < PERIOD_FRAMES; frameOffset++) {
            int frameId = (int) ((firstFrameId + frameOffset) & 0xFF_FFFFL);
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

    private static void parkUntil(long deadlineNanos) {
        while(!Thread.currentThread().isInterrupted()) {
            long remainingNanos = deadlineNanos - System.nanoTime();
            if(remainingNanos <= 0) {
                return;
            }
            LockSupport.parkNanos(remainingNanos);
        }
    }

    private static boolean isThreadAlive(String threadName) {
        return Thread.getAllStackTraces().keySet().stream()
                .anyMatch(thread -> thread.isAlive() && threadName.equals(thread.getName()));
    }

    private static final class SeededBoundedJitter implements JitterSource {
        private final SplittableRandom random;
        private final long upperBoundExclusive;

        private SeededBoundedJitter(long seed, long maximumDelayNanos) {
            random = new SplittableRandom(seed);
            upperBoundExclusive = Math.addExact(maximumDelayNanos, 1L);
        }

        @Override
        public long delayNanos(long cycleIndex) {
            return random.nextLong(upperBoundExclusive);
        }
    }

    private static final class PatternValidatingOutput implements PcmOutput {
        private final AtomicReference<Throwable> validationFailure = new AtomicReference<>();
        private long nonSilenceFrames;
        private long lastExpandedFrameId = -1;
        private int previousRawFrameId = -1;
        private long frameIdEpoch;

        @Override
        public void write(byte[] pcm, int offset, int length) {
            if(validationFailure.get() != null) {
                return;
            }
            try {
                if(offset % FRAME_BYTES != 0 || length != PERIOD_BYTES) {
                    throw new AssertionError("Output period is not exactly frame-aligned");
                }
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
                    int rawFrameId = low | (middle << 8) | (high << 16);
                    if(previousRawFrameId >= 0 && rawFrameId == previousRawFrameId) {
                        throw new AssertionError("Duplicate PCM frame ID: " + rawFrameId);
                    }
                    if(previousRawFrameId >= 0 && rawFrameId < previousRawFrameId) {
                        if((long) previousRawFrameId - rawFrameId <= FRAME_ID_RANGE / 2) {
                            throw new AssertionError(
                                    "PCM frame IDs moved backwards: "
                                            + previousRawFrameId + " then " + rawFrameId
                            );
                        }
                        frameIdEpoch++;
                    }
                    long expandedFrameId = frameIdEpoch * FRAME_ID_RANGE + rawFrameId;
                    if(expandedFrameId <= lastExpandedFrameId) {
                        throw new AssertionError("PCM frame IDs are not strictly increasing");
                    }
                    previousRawFrameId = rawFrameId;
                    lastExpandedFrameId = expandedFrameId;
                    nonSilenceFrames++;
                }
            } catch(Throwable failure) {
                validationFailure.compareAndSet(null, failure);
            }
        }

        private Throwable validationFailure() {
            return validationFailure.get();
        }

        private long nonSilenceFrames() {
            return nonSilenceFrames;
        }
    }
}
