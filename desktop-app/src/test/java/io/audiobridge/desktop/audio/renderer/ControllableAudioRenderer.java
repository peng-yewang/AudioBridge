package io.audiobridge.desktop.audio.renderer;

import io.audiobridge.desktop.audio.pipeline.AudioPipeline;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public final class ControllableAudioRenderer implements AudioRenderer {
    private final CompletableFuture<Void> start = new CompletableFuture<>();
    private final CompletableFuture<Void> termination = new CompletableFuture<>();
    private final CountDownLatch stopSignal = new CountDownLatch(1);
    private final AtomicInteger startCount = new AtomicInteger();
    private final AtomicInteger stopCount = new AtomicInteger();

    private volatile Consumer<Throwable> failureListener = ignored -> {};
    private volatile RuntimeException stopFailure;
    private volatile AudioPipeline observedPipeline;
    private volatile boolean pipelineRunningAtStart;

    @Override
    public CompletableFuture<Void> start() {
        startCount.incrementAndGet();
        AudioPipeline pipeline = observedPipeline;
        pipelineRunningAtStart = pipeline != null && pipeline.metrics().running();
        return start;
    }

    @Override
    public CompletableFuture<Void> stop() {
        stopCount.incrementAndGet();
        stopSignal.countDown();
        RuntimeException failure = stopFailure;
        if(failure != null) {
            throw failure;
        }
        return termination;
    }

    @Override
    public CompletableFuture<Void> termination() {
        return termination;
    }

    @Override
    public RendererMetrics metrics() {
        RendererState state = termination.isDone()
                ? RendererState.STOPPED
                : startCount.get() == 0 ? RendererState.NEW : RendererState.RUNNING;
        return new RendererMetrics(
                RendererBackend.SIMULATED,
                state,
                false,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                observedPipeline == null ? 0 : observedPipeline.bufferedBytes(),
                0,
                0,
                0.0,
                0,
                0,
                null
        );
    }

    public ControllableAudioRenderer observe(AudioPipeline pipeline) {
        observedPipeline = Objects.requireNonNull(pipeline, "Pipeline must not be null");
        return this;
    }

    public ControllableAudioRenderer failStartWith(RuntimeException failure) {
        failStart(failure);
        return this;
    }

    public void completeStart() {
        start.complete(null);
    }

    public void failStart(Throwable failure) {
        start.completeExceptionally(Objects.requireNonNull(
                failure,
                "Start failure must not be null"
        ));
    }

    public ControllableAudioRenderer failStopWith(RuntimeException failure) {
        stopFailure = Objects.requireNonNull(failure, "Stop failure must not be null");
        return this;
    }

    public void attachFailureListener(Consumer<Throwable> listener) {
        failureListener = Objects.requireNonNull(listener, "Failure listener must not be null");
    }

    public void reportFailure(Throwable failure) {
        failureListener.accept(Objects.requireNonNull(failure, "Failure must not be null"));
    }

    public void completeTermination() {
        termination.complete(null);
    }

    public void failTermination(Throwable failure) {
        termination.completeExceptionally(
                Objects.requireNonNull(failure, "Termination failure must not be null")
        );
    }

    public boolean awaitStop(Duration timeout) throws InterruptedException {
        return stopSignal.await(timeout.toNanos(), TimeUnit.NANOSECONDS);
    }

    public int startCount() {
        return startCount.get();
    }

    public int stopCount() {
        return stopCount.get();
    }

    public boolean pipelineRunningAtStart() {
        return pipelineRunningAtStart;
    }
}
