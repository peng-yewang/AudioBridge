package io.audiobridge.desktop.audio.renderer;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.desktop.audio.pipeline.AudioPipeline;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimulatedAudioRendererLifecycleTest {
    private static final long PERIOD_NANOS = 10_000_000L;
    private static final Duration TEST_TIMEOUT = Duration.ofSeconds(5);

    @Test
    void repeatedStartCreatesExactlyOneNamedPlatformThread() {
        assertTimeoutPreemptively(TEST_TIMEOUT, () -> {
            String sessionId = "one-thread-" + UUID.randomUUID();
            ControlledWaitStrategy waitStrategy = new ControlledWaitStrategy();
            SimulatedAudioRenderer renderer = renderer(
                    sessionId,
                    new ManualClock(0L),
                    waitStrategy,
                    JitterSource.none(),
                    new DiscardingPcmOutput(),
                    ignored -> {}
            );
            try {
                renderer.start();
                WaitCall firstWait = waitStrategy.awaitNextWait();

                renderer.start();
                renderer.start();

                assertAll(
                        () -> assertEquals(
                                "audiobridge-render-" + sessionId,
                                firstWait.thread().getName()
                        ),
                        () -> assertFalse(firstWait.thread().isVirtual()),
                        () -> assertEquals(Set.of(firstWait.thread()), waitStrategy.threads()),
                        () -> assertFalse(waitStrategy.awaitSecondThread(Duration.ofMillis(250)))
                );
            } finally {
                renderer.stop().get(5, TimeUnit.SECONDS);
            }
        });
    }

    @Test
    void synchronousThreadStartFailureCompletesReadinessWithoutReportingRuntimeFailure() {
        IllegalStateException failure = new IllegalStateException("thread start failed");
        List<Throwable> reportedFailures = new CopyOnWriteArrayList<>();
        SimulatedAudioRenderer renderer = renderer(
                "thread-start-failure",
                new ManualClock(0L),
                new ControlledWaitStrategy(),
                JitterSource.none(),
                new DiscardingPcmOutput(),
                reportedFailures::add,
                thread -> {
                    throw failure;
                }
        );

        CompletableFuture<Void> readiness = renderer.start();

        java.util.concurrent.CompletionException completion = assertThrows(
                java.util.concurrent.CompletionException.class,
                readiness::join
        );
        assertAll(
                () -> assertSame(failure, completion.getCause()),
                () -> assertTrue(renderer.termination().isDone()),
                () -> assertEquals(RendererState.FAILED, renderer.metrics().state()),
                () -> assertFalse(renderer.metrics().threadAlive()),
                () -> assertTrue(reportedFailures.isEmpty())
        );
    }

    @Test
    void stopBeforeStartCancelsSharedReadinessAndMovesDirectlyToStopped() {
        List<Throwable> reportedFailures = new CopyOnWriteArrayList<>();
        SimulatedAudioRenderer renderer = renderer(
                "never-started",
                new ManualClock(7L),
                new ControlledWaitStrategy(),
                JitterSource.none(),
                new DiscardingPcmOutput(),
                reportedFailures::add
        );

        CompletableFuture<Void> termination = renderer.termination();
        CompletableFuture<Void> stopped = renderer.stop();
        CompletableFuture<Void> readiness = renderer.start();

        assertAll(
                () -> assertSame(termination, stopped),
                () -> assertSame(stopped, renderer.stop()),
                () -> assertSame(readiness, renderer.start()),
                () -> assertTrue(stopped.isDone()),
                () -> assertFalse(stopped.isCompletedExceptionally()),
                () -> assertTrue(readiness.isDone()),
                () -> assertThrows(
                        CancellationException.class,
                        () -> readiness.get(1, TimeUnit.SECONDS)
                ),
                () -> assertEquals(RendererState.STOPPED, renderer.metrics().state()),
                () -> assertFalse(renderer.metrics().threadAlive()),
                () -> assertTrue(reportedFailures.isEmpty())
        );
    }

    @Test
    void runningStopIsNonBlockingIdempotentAndCompletesAfterThreadCleanup() {
        assertTimeoutPreemptively(TEST_TIMEOUT, () -> {
            ControlledWaitStrategy waitStrategy = new ControlledWaitStrategy();
            SimulatedAudioRenderer renderer = renderer(
                    "running-stop",
                    new ManualClock(0L),
                    waitStrategy,
                    JitterSource.none(),
                    new DiscardingPcmOutput(),
                    ignored -> {}
            );

            renderer.start();
            waitStrategy.awaitNextWait();
            CompletableFuture<Void> first = renderer.stop();

            assertSame(first, renderer.stop());
            assertSame(first, renderer.termination());
            first.get(5, TimeUnit.SECONDS);
            assertAll(
                    () -> assertEquals(RendererState.STOPPED, renderer.metrics().state()),
                    () -> assertFalse(renderer.metrics().threadAlive())
            );
        });
    }

    @Test
    void onTimeCyclesAdvanceByLiteralTenMillisecondAbsoluteDeadlines() {
        assertTimeoutPreemptively(TEST_TIMEOUT, () -> {
            ManualClock clock = new ManualClock(1_000_000L);
            ControlledWaitStrategy waitStrategy = new ControlledWaitStrategy();
            SimulatedAudioRenderer renderer = renderer(
                    "absolute-deadlines",
                    clock,
                    waitStrategy,
                    JitterSource.none(),
                    new DiscardingPcmOutput(),
                    ignored -> {}
            );
            try {
                renderer.start();
                WaitCall first = waitStrategy.awaitNextWait();
                assertEquals(11_000_000L, first.deadlineNanos());

                first.releaseAt(clock, 11_000_000L);
                WaitCall second = waitStrategy.awaitNextWait();
                assertEquals(21_000_000L, second.deadlineNanos());

                second.releaseAt(clock, 21_000_000L);
                WaitCall third = waitStrategy.awaitNextWait();
                assertEquals(31_000_000L, third.deadlineNanos());
                assertEquals(0L, renderer.metrics().deadlineMissCount());
            } finally {
                renderer.stop().get(5, TimeUnit.SECONDS);
            }
        });
    }

    @Test
    void fullPeriodLatenessRecordsOneMissAndReanchorsFromCurrentTime() {
        assertTimeoutPreemptively(TEST_TIMEOUT, () -> {
            ManualClock clock = new ManualClock(0L);
            ControlledWaitStrategy waitStrategy = new ControlledWaitStrategy();
            SimulatedAudioRenderer renderer = renderer(
                    "late-deadline",
                    clock,
                    waitStrategy,
                    JitterSource.none(),
                    new DiscardingPcmOutput(),
                    ignored -> {}
            );
            try {
                renderer.start();
                WaitCall first = waitStrategy.awaitNextWait();
                assertEquals(10_000_000L, first.deadlineNanos());

                first.releaseAt(clock, 20_000_000L);
                WaitCall second = waitStrategy.awaitNextWait();

                assertAll(
                        () -> assertEquals(30_000_000L, second.deadlineNanos()),
                        () -> assertEquals(1L, renderer.metrics().deadlineMissCount()),
                        () -> assertEquals(
                                10_000_000L,
                                renderer.metrics().maximumDeadlineLatenessNanos()
                        )
                );
            } finally {
                renderer.stop().get(5, TimeUnit.SECONDS);
            }
        });
    }

    @Test
    void deterministicJitterChangesOnlyWaitDeadlinesAndNeverPeriodBytes() {
        assertTimeoutPreemptively(TEST_TIMEOUT, () -> {
            ManualClock clock = new ManualClock(0L);
            ControlledWaitStrategy waitStrategy = new ControlledWaitStrategy();
            RecordingOutput output = new RecordingOutput();
            long[] jitterNanos = {2_000_000L, 3_000_000L, 1_000_000L};
            SimulatedAudioRenderer renderer = renderer(
                    "jitter",
                    clock,
                    waitStrategy,
                    cycleIndex -> jitterNanos[Math.toIntExact(cycleIndex)],
                    output,
                    ignored -> {}
            );
            try {
                renderer.start();
                WaitCall first = waitStrategy.awaitNextWait();
                assertEquals(12_000_000L, first.deadlineNanos());

                first.releaseAt(clock, 12_000_000L);
                WaitCall second = waitStrategy.awaitNextWait();
                assertEquals(23_000_000L, second.deadlineNanos());

                second.releaseAt(clock, 23_000_000L);
                WaitCall third = waitStrategy.awaitNextWait();
                assertAll(
                        () -> assertEquals(31_000_000L, third.deadlineNanos()),
                        () -> assertEquals(List.of(1_920, 1_920), output.periodLengths()),
                        () -> assertEquals(2L, renderer.metrics().renderCycleCount())
                );
            } finally {
                renderer.stop().get(5, TimeUnit.SECONDS);
            }
        });
    }

    @Test
    void waitExceptionFailsOnceAndStillCompletesTerminationNormally() {
        assertTimeoutPreemptively(TEST_TIMEOUT, () -> {
            IllegalStateException failure = new IllegalStateException("wait failed");
            List<Throwable> reportedFailures = new CopyOnWriteArrayList<>();
            RenderWaitStrategy waitStrategy = (deadline, clock, stopRequested) -> {
                throw failure;
            };
            SimulatedAudioRenderer renderer = renderer(
                    "wait-failure",
                    new ManualClock(0L),
                    waitStrategy,
                    JitterSource.none(),
                    new DiscardingPcmOutput(),
                    reportedFailures::add
            );

            renderer.start();
            CompletableFuture<Void> termination = renderer.termination();
            assertDoesNotThrow(() -> termination.get(5, TimeUnit.SECONDS));

            assertAll(
                    () -> assertFalse(termination.isCompletedExceptionally()),
                    () -> assertEquals(RendererState.FAILED, renderer.metrics().state()),
                    () -> assertFalse(renderer.metrics().threadAlive()),
                    () -> assertTrue(renderer.metrics().failureReason().contains("wait failed")),
                    () -> assertEquals(List.of(failure), reportedFailures),
                    () -> assertSame(termination, renderer.stop())
            );
        });
    }

    @Test
    void listenerRethrowingTheOriginalFailureCannotPreventNormalTermination() {
        assertTimeoutPreemptively(TEST_TIMEOUT, () -> {
            IllegalStateException failure = new IllegalStateException("wait failed");
            AtomicLong listenerCallCount = new AtomicLong();
            AtomicReference<Throwable> reportedFailure = new AtomicReference<>();
            RenderWaitStrategy waitStrategy = (deadline, clock, stopRequested) -> {
                throw failure;
            };
            SimulatedAudioRenderer renderer = renderer(
                    "self-rethrowing-listener",
                    new ManualClock(0L),
                    waitStrategy,
                    JitterSource.none(),
                    new DiscardingPcmOutput(),
                    receivedFailure -> {
                        listenerCallCount.incrementAndGet();
                        reportedFailure.set(receivedFailure);
                        throw failure;
                    }
            );

            renderer.start();
            CompletableFuture<Void> termination = renderer.termination();

            assertAll(
                    () -> assertDoesNotThrow(() -> termination.get(1, TimeUnit.SECONDS)),
                    () -> assertFalse(termination.isCompletedExceptionally()),
                    () -> assertEquals(RendererState.FAILED, renderer.metrics().state()),
                    () -> assertSame(failure, reportedFailure.get()),
                    () -> assertEquals(1L, listenerCallCount.get()),
                    () -> assertFalse(renderer.metrics().threadAlive())
            );
        });
    }

    @Test
    void outputExceptionFailsOnceAndStillCompletesTerminationNormally() {
        assertTimeoutPreemptively(TEST_TIMEOUT, () -> {
            ManualClock clock = new ManualClock(0L);
            ControlledWaitStrategy waitStrategy = new ControlledWaitStrategy();
            IllegalArgumentException failure = new IllegalArgumentException("output failed");
            List<Throwable> reportedFailures = new CopyOnWriteArrayList<>();
            SimulatedAudioRenderer renderer = renderer(
                    "output-failure",
                    clock,
                    waitStrategy,
                    JitterSource.none(),
                    (pcm, offset, length) -> {
                        throw failure;
                    },
                    reportedFailures::add
            );

            renderer.start();
            waitStrategy.awaitNextWait().releaseAt(clock, PERIOD_NANOS);
            CompletableFuture<Void> termination = renderer.termination();
            assertDoesNotThrow(() -> termination.get(5, TimeUnit.SECONDS));

            assertAll(
                    () -> assertFalse(termination.isCompletedExceptionally()),
                    () -> assertEquals(RendererState.FAILED, renderer.metrics().state()),
                    () -> assertFalse(renderer.metrics().threadAlive()),
                    () -> assertTrue(renderer.metrics().failureReason().contains("output failed")),
                    () -> assertEquals(List.of(failure), reportedFailures),
                    () -> assertSame(termination, renderer.stop())
            );
        });
    }

    @Test
    void interruptingTheRenderThreadTerminatesInsteadOfSpinningPastWait() {
        assertTimeoutPreemptively(TEST_TIMEOUT, () -> {
            ControlledWaitStrategy waitStrategy = new ControlledWaitStrategy();
            List<Throwable> reportedFailures = new CopyOnWriteArrayList<>();
            SimulatedAudioRenderer renderer = renderer(
                    "interrupted",
                    new ManualClock(0L),
                    waitStrategy,
                    JitterSource.none(),
                    new DiscardingPcmOutput(),
                    reportedFailures::add
            );

            renderer.start();
            WaitCall first = waitStrategy.awaitNextWait();
            first.thread().interrupt();
            renderer.termination().get(5, TimeUnit.SECONDS);

            assertAll(
                    () -> assertEquals(1, waitStrategy.waitCount()),
                    () -> assertEquals(RendererState.STOPPED, renderer.metrics().state()),
                    () -> assertFalse(renderer.metrics().threadAlive()),
                    () -> assertTrue(reportedFailures.isEmpty())
            );
        });
    }

    @Test
    void stopRacingAfterWakeDoesNotTurnNormalShutdownIntoFailure() {
        assertTimeoutPreemptively(TEST_TIMEOUT, () -> {
            BlockingSecondReadClock clock = new BlockingSecondReadClock();
            ControlledWaitStrategy waitStrategy = new ControlledWaitStrategy();
            List<Throwable> reportedFailures = new CopyOnWriteArrayList<>();
            SimulatedAudioRenderer renderer = renderer(
                    "stop-race",
                    clock,
                    waitStrategy,
                    JitterSource.none(),
                    new DiscardingPcmOutput(),
                    reportedFailures::add
            );

            renderer.start();
            waitStrategy.awaitNextWait().release();
            clock.awaitBlockedRead();
            CompletableFuture<Void> termination = renderer.stop();
            assertEquals(RendererState.STOPPING, renderer.metrics().state());
            clock.releaseBlockedRead();
            termination.get(5, TimeUnit.SECONDS);

            assertAll(
                    () -> assertEquals(RendererState.STOPPED, renderer.metrics().state()),
                    () -> assertFalse(renderer.metrics().threadAlive()),
                    () -> assertTrue(reportedFailures.isEmpty())
            );
        });
    }

    private static SimulatedAudioRenderer renderer(
            String sessionId,
            RendererClock clock,
            RenderWaitStrategy waitStrategy,
            JitterSource jitterSource,
            PcmOutput output,
            java.util.function.Consumer<Throwable> failureListener
    ) {
        return renderer(
                sessionId,
                clock,
                waitStrategy,
                jitterSource,
                output,
                failureListener,
                Thread::start
        );
    }

    private static SimulatedAudioRenderer renderer(
            String sessionId,
            RendererClock clock,
            RenderWaitStrategy waitStrategy,
            JitterSource jitterSource,
            PcmOutput output,
            java.util.function.Consumer<Throwable> failureListener,
            RenderThreadStarter threadStarter
    ) {
        AudioPipeline pipeline = new AudioPipeline(PcmAudioFormat.DESKTOP_PCM, 19_200);
        return new SimulatedAudioRenderer(
                sessionId,
                pipeline,
                RendererConfig.stableDefault(),
                output,
                jitterSource,
                clock,
                waitStrategy,
                failureListener,
                threadStarter
        );
    }

    private static final class ManualClock implements RendererClock {
        private final AtomicLong nowNanos;

        private ManualClock(long initialNanos) {
            nowNanos = new AtomicLong(initialNanos);
        }

        @Override
        public long nanoTime() {
            return nowNanos.get();
        }

        private void set(long nowNanos) {
            this.nowNanos.set(nowNanos);
        }
    }

    private static final class BlockingSecondReadClock implements RendererClock {
        private final AtomicInteger reads = new AtomicInteger();
        private final CountDownLatch blockedRead = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        @Override
        public long nanoTime() {
            if(reads.incrementAndGet() != 2) {
                return 0L;
            }
            blockedRead.countDown();
            awaitUninterruptibly(release);
            return PERIOD_NANOS;
        }

        private void awaitBlockedRead() throws InterruptedException {
            assertTrue(blockedRead.await(5, TimeUnit.SECONDS));
        }

        private void releaseBlockedRead() {
            release.countDown();
        }

        private static void awaitUninterruptibly(CountDownLatch latch) {
            boolean interrupted = false;
            while(true) {
                try {
                    latch.await();
                    break;
                } catch(InterruptedException ignored) {
                    interrupted = true;
                }
            }
            if(interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static final class ControlledWaitStrategy implements RenderWaitStrategy {
        private final BlockingQueue<WaitCall> waits = new LinkedBlockingQueue<>();
        private final Set<Thread> threads = ConcurrentHashMap.newKeySet();
        private final AtomicReference<Thread> firstThread = new AtomicReference<>();
        private final CountDownLatch secondThread = new CountDownLatch(1);
        private final AtomicLong waitCount = new AtomicLong();

        @Override
        public void awaitUntil(
                long deadlineNanos,
                RendererClock clock,
                BooleanSupplier stopRequested
        ) {
            Thread current = Thread.currentThread();
            Thread initial = firstThread.updateAndGet(existing -> existing == null ? current : existing);
            if(initial != current) {
                secondThread.countDown();
            }
            threads.add(current);
            waitCount.incrementAndGet();
            WaitCall wait = new WaitCall(deadlineNanos, current);
            waits.add(wait);
            try {
                wait.awaitRelease();
            } catch(InterruptedException interrupted) {
                current.interrupt();
            }
        }

        private WaitCall awaitNextWait() throws InterruptedException {
            WaitCall wait = waits.poll(5, TimeUnit.SECONDS);
            if(wait == null) {
                throw new AssertionError("Renderer did not publish its next deadline");
            }
            return wait;
        }

        private boolean awaitSecondThread(Duration timeout) throws InterruptedException {
            return secondThread.await(timeout.toNanos(), TimeUnit.NANOSECONDS);
        }

        private Set<Thread> threads() {
            return Set.copyOf(threads);
        }

        private long waitCount() {
            return waitCount.get();
        }
    }

    private static final class WaitCall {
        private final long deadlineNanos;
        private final Thread thread;
        private final CountDownLatch release = new CountDownLatch(1);

        private WaitCall(long deadlineNanos, Thread thread) {
            this.deadlineNanos = deadlineNanos;
            this.thread = thread;
        }

        private long deadlineNanos() {
            return deadlineNanos;
        }

        private Thread thread() {
            return thread;
        }

        private void awaitRelease() throws InterruptedException {
            release.await();
        }

        private void releaseAt(ManualClock clock, long nowNanos) {
            clock.set(nowNanos);
            release();
        }

        private void release() {
            release.countDown();
        }
    }

    private static final class RecordingOutput implements PcmOutput {
        private final List<Integer> periodLengths = new CopyOnWriteArrayList<>();

        @Override
        public void write(byte[] pcm, int offset, int length) {
            periodLengths.add(length);
        }

        private List<Integer> periodLengths() {
            return List.copyOf(periodLengths);
        }
    }
}
