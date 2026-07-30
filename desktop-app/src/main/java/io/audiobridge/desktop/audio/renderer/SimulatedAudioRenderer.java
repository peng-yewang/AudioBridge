package io.audiobridge.desktop.audio.renderer;

import io.audiobridge.desktop.audio.pipeline.AudioPipeline;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public final class SimulatedAudioRenderer implements AudioRenderer {
    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    private final Object lifecycleMonitor = new Object();
    private final String threadName;
    private final PcmRenderCycle renderCycle;
    private final RendererClock clock;
    private final RenderWaitStrategy waitStrategy;
    private final JitterSource jitterSource;
    private final Consumer<Throwable> failureListener;
    private final RenderThreadStarter threadStarter;
    private final BooleanSupplier stopSignal = () -> this.stopRequested;
    private final long periodNanos;
    private final int periodFrames;
    private final CompletableFuture<Void> start = new CompletableFuture<>();
    private final CompletableFuture<Void> termination = new CompletableFuture<>();

    private volatile boolean stopRequested;
    private volatile boolean threadAlive;
    private volatile long deadlineMissCount;
    private volatile long maximumDeadlineLatenessNanos;
    private volatile long startedAtNanos;
    private volatile long stoppedAtNanos;
    private Thread renderThread;

    public SimulatedAudioRenderer(
            String sessionId,
            AudioPipeline pipeline,
            Consumer<Throwable> failureListener
    ) {
        this(
                sessionId,
                pipeline,
                RendererConfig.stableDefault(),
                new DiscardingPcmOutput(),
                JitterSource.none(),
                failureListener
        );
    }

    public SimulatedAudioRenderer(
            String sessionId,
            AudioPipeline pipeline,
            RendererConfig config,
            PcmOutput output,
            JitterSource jitterSource,
            Consumer<Throwable> failureListener
    ) {
        this(
                sessionId,
                pipeline,
                config,
                output,
                jitterSource,
                failureListener,
                Thread::start
        );
    }

    public SimulatedAudioRenderer(
            String sessionId,
            AudioPipeline pipeline,
            RendererConfig config,
            PcmOutput output,
            JitterSource jitterSource,
            Consumer<Throwable> failureListener,
            RenderThreadStarter threadStarter
    ) {
        this(
                sessionId,
                pipeline,
                config,
                output,
                jitterSource,
                System::nanoTime,
                new ParkingRenderWaitStrategy(
                        Objects.requireNonNull(config, "Renderer config must not be null")
                                .maxParkSliceNanos()
                ),
                failureListener,
                threadStarter
        );
    }

    SimulatedAudioRenderer(
            String sessionId,
            AudioPipeline pipeline,
            RendererConfig config,
            PcmOutput output,
            JitterSource jitterSource,
            RendererClock clock,
            RenderWaitStrategy waitStrategy,
            Consumer<Throwable> failureListener
    ) {
        this(
                sessionId,
                pipeline,
                config,
                output,
                jitterSource,
                clock,
                waitStrategy,
                failureListener,
                Thread::start
        );
    }

    SimulatedAudioRenderer(
            String sessionId,
            AudioPipeline pipeline,
            RendererConfig config,
            PcmOutput output,
            JitterSource jitterSource,
            RendererClock clock,
            RenderWaitStrategy waitStrategy,
            Consumer<Throwable> failureListener,
            RenderThreadStarter threadStarter
    ) {
        String checkedSessionId = Objects.requireNonNull(
                sessionId,
                "Session id must not be null"
        );
        AudioPipeline checkedPipeline = Objects.requireNonNull(
                pipeline,
                "Audio pipeline must not be null"
        );
        RendererConfig checkedConfig = Objects.requireNonNull(
                config,
                "Renderer config must not be null"
        );
        threadName = "audiobridge-render-" + checkedSessionId;
        renderCycle = new PcmRenderCycle(checkedPipeline, checkedConfig, output);
        this.jitterSource = Objects.requireNonNull(
                jitterSource,
                "Jitter source must not be null"
        );
        this.clock = Objects.requireNonNull(clock, "Renderer clock must not be null");
        this.waitStrategy = Objects.requireNonNull(
                waitStrategy,
                "Render wait strategy must not be null"
        );
        this.failureListener = Objects.requireNonNull(
                failureListener,
                "Failure listener must not be null"
        );
        this.threadStarter = Objects.requireNonNull(
                threadStarter,
                "Render thread starter must not be null"
        );
        periodNanos = Math.multiplyExact(
                (long) checkedConfig.periodFrames(),
                NANOS_PER_SECOND
        ) / checkedPipeline.format().sampleRate();
        periodFrames = checkedConfig.periodFrames();
        if(periodNanos <= 0) {
            throw new IllegalArgumentException(
                    "Renderer period must be at least one nanosecond"
            );
        }
    }

    @Override
    public CompletableFuture<Void> start() {
        synchronized(lifecycleMonitor) {
            if(renderCycle.state() != RendererState.NEW || renderThread != null) {
                return start;
            }

            renderCycle.begin();
            Thread thread = new Thread(this::runRenderLoop, threadName);
            renderThread = thread;
            threadAlive = true;
            try {
                threadStarter.start(thread);
                start.complete(null);
            } catch(RuntimeException | Error startFailure) {
                renderThread = null;
                threadAlive = false;
                stopRequested = true;
                stoppedAtNanos = clock.nanoTime();
                renderCycle.fail(startFailure);
                start.completeExceptionally(startFailure);
                termination.complete(null);
            }
        }
        return start;
    }

    @Override
    public CompletableFuture<Void> stop() {
        boolean completeWithoutThread = false;
        CancellationException cancelledStartup = null;
        synchronized(lifecycleMonitor) {
            if(termination.isDone()) {
                return termination;
            }

            stopRequested = true;
            if(renderThread == null) {
                renderCycle.markStopped();
                stoppedAtNanos = clock.nanoTime();
                completeWithoutThread = true;
                cancelledStartup = new CancellationException(
                        "Simulated renderer stopped before becoming ready"
                );
            } else {
                renderThread.interrupt();
            }
        }
        if(completeWithoutThread) {
            start.completeExceptionally(cancelledStartup);
            termination.complete(null);
        }
        return termination;
    }

    @Override
    public CompletableFuture<Void> termination() {
        return termination;
    }

    @Override
    public RendererMetrics metrics() {
        RendererState state = renderCycle.state();
        if(stopRequested && threadAlive && state != RendererState.FAILED) {
            state = RendererState.STOPPING;
        }
        return new RendererMetrics(
                RendererBackend.SIMULATED,
                state,
                threadAlive,
                periodFrames,
                periodFrames,
                renderCycle.renderCycleCount(),
                renderCycle.prebufferCycleCount(),
                renderCycle.requestedPcmBytes(),
                renderCycle.readPcmBytes(),
                renderCycle.silenceBytes(),
                renderCycle.underflowCount(),
                renderCycle.rebufferCount(),
                deadlineMissCount,
                maximumDeadlineLatenessNanos,
                renderCycle.currentBufferBytes(),
                renderCycle.minimumBufferBytes(),
                renderCycle.maximumBufferBytes(),
                renderCycle.averageBufferBytes(),
                startedAtNanos,
                stoppedAtNanos,
                renderCycle.failureReason()
        );
    }

    private void runRenderLoop() {
        Throwable failure = null;
        try {
            startedAtNanos = clock.nanoTime();
            long nextDeadlineNanos = Math.addExact(startedAtNanos, periodNanos);
            long cycleIndex = 0L;

            while(!stopRequested && !Thread.currentThread().isInterrupted()) {
                long jitterNanos = jitterSource.delayNanos(cycleIndex);
                if(jitterNanos < 0) {
                    throw new IllegalArgumentException(
                            "Jitter delay must not be negative: " + jitterNanos
                    );
                }
                long waitDeadlineNanos = Math.addExact(nextDeadlineNanos, jitterNanos);
                waitStrategy.awaitUntil(waitDeadlineNanos, clock, stopSignal);
                if(stopRequested || Thread.currentThread().isInterrupted()) {
                    break;
                }

                long nowNanos = clock.nanoTime();
                long latenessNanos = nowNanos - nextDeadlineNanos;
                boolean missedDeadline = latenessNanos >= periodNanos;
                if(missedDeadline) {
                    deadlineMissCount++;
                    maximumDeadlineLatenessNanos = Math.max(
                            maximumDeadlineLatenessNanos,
                            latenessNanos
                    );
                }

                renderCycle.renderPeriod();
                nextDeadlineNanos = missedDeadline
                        ? Math.addExact(nowNanos, periodNanos)
                        : Math.addExact(nextDeadlineNanos, periodNanos);
                cycleIndex++;
            }
        } catch(RuntimeException | Error unexpectedFailure) {
            failure = unexpectedFailure;
            renderCycle.fail(unexpectedFailure);
        } finally {
            synchronized(lifecycleMonitor) {
                if(renderCycle.state() != RendererState.FAILED) {
                    renderCycle.markStopping();
                    renderCycle.markStopped();
                }
                stoppedAtNanos = clock.nanoTime();
                threadAlive = false;
            }
            if(failure != null) {
                reportRuntimeFailureAfterReadiness(failure);
            }
            termination.complete(null);
        }
    }

    private void reportRuntimeFailureAfterReadiness(Throwable failure) {
        start.whenComplete((ignored, startupFailure) -> {
            if(startupFailure == null) {
                reportFailure(failure);
            }
        });
    }

    private void reportFailure(Throwable failure) {
        try {
            failureListener.accept(failure);
        } catch(RuntimeException | Error listenerFailure) {
            if(listenerFailure != failure) {
                failure.addSuppressed(listenerFailure);
            }
        }
    }
}
