package io.audiobridge.desktop.audio.wasapi;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.desktop.audio.pipeline.AudioPipeline;
import io.audiobridge.desktop.audio.renderer.AudioRenderer;
import io.audiobridge.desktop.audio.renderer.PcmBufferFiller;
import io.audiobridge.desktop.audio.renderer.RendererBackend;
import io.audiobridge.desktop.audio.renderer.RendererMetrics;
import io.audiobridge.desktop.audio.renderer.RendererState;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Event-driven shared-mode WASAPI renderer.
 *
 * <p>The renderer thread owns the complete stream lifecycle. The only stream method invoked by
 * another thread is {@link WasapiStream#signalStop()}, under the same monitor used to unpublish
 * the stream before it is closed.</p>
 */
public final class WasapiAudioRenderer implements AudioRenderer {
    private final Object lifecycleMonitor = new Object();
    private final String threadName;
    private final PcmAudioFormat format;
    private final WasapiRendererConfig config;
    private final WasapiStreamFactory streamFactory;
    private final PcmBufferFiller filler;
    private final Consumer<Throwable> failureListener;
    private final CompletableFuture<Void> readiness = new CompletableFuture<>();
    private final CompletableFuture<Void> termination = new CompletableFuture<>();

    private volatile boolean stopRequested;
    private volatile int enginePeriodFrames;
    private volatile int endpointBufferFrames;
    private volatile long startedAtNanos;
    private volatile long stoppedAtNanos;

    private volatile Thread renderThread;
    private WasapiStream publishedStream;
    private boolean stopSignalled;
    private Throwable stopSignalFailure;

    public WasapiAudioRenderer(
            String sessionId,
            AudioPipeline pipeline,
            Consumer<Throwable> failureListener
    ) {
        this(
                sessionId,
                pipeline,
                WasapiRendererConfig.stableDefault(),
                new JnaWasapiStreamFactory(),
                failureListener
        );
    }

    public WasapiAudioRenderer(
            String sessionId,
            AudioPipeline pipeline,
            WasapiRendererConfig config,
            WasapiStreamFactory streamFactory,
            Consumer<Throwable> failureListener
    ) {
        String checkedSessionId = Objects.requireNonNull(sessionId, "Session id must not be null");
        AudioPipeline checkedPipeline = Objects.requireNonNull(
                pipeline,
                "Audio pipeline must not be null"
        );
        this.config = Objects.requireNonNull(config, "WASAPI renderer config must not be null");
        this.streamFactory = Objects.requireNonNull(
                streamFactory,
                "WASAPI stream factory must not be null"
        );
        this.failureListener = Objects.requireNonNull(
                failureListener,
                "Failure listener must not be null"
        );
        format = checkedPipeline.format();
        if(this.config.prebufferBytes(format) > checkedPipeline.capacityBytes()) {
            throw new IllegalArgumentException(
                    "Prebuffer exceeds pipeline capacity: " + checkedPipeline.capacityBytes()
            );
        }
        filler = new PcmBufferFiller(
                checkedPipeline,
                this.config.prebufferFrames(),
                this.config.rebufferOnUnderflow()
        );
        threadName = "audiobridge-wasapi-" + checkedSessionId;
    }

    @Override
    public CompletableFuture<Void> start() {
        synchronized(lifecycleMonitor) {
            if(renderThread != null || readiness.isDone() || termination.isDone()) {
                return readiness;
            }

            filler.begin();
            Thread thread = new Thread(this::runRenderLoop, threadName);
            renderThread = thread;
            try {
                thread.start();
            } catch(RuntimeException | Error startFailure) {
                stopRequested = true;
                stoppedAtNanos = System.nanoTime();
                filler.fail(startFailure);
                readiness.completeExceptionally(startFailure);
                termination.complete(null);
            }
            return readiness;
        }
    }

    @Override
    public CompletableFuture<Void> stop() {
        boolean completeWithoutThread = false;
        synchronized(lifecycleMonitor) {
            if(termination.isDone()) {
                return termination;
            }

            stopRequested = true;
            if(renderThread == null) {
                filler.markStopped();
                stoppedAtNanos = System.nanoTime();
                readiness.completeExceptionally(startupCancellation());
                completeWithoutThread = true;
            } else if(publishedStream != null && !stopSignalled) {
                try {
                    publishedStream.signalStop();
                    stopSignalled = true;
                } catch(RuntimeException | Error failure) {
                    rememberStopSignalFailure(failure);
                }
            }
        }
        if(completeWithoutThread) {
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
        RendererState state = filler.state();
        Thread thread = renderThread;
        boolean threadAlive = thread != null && thread.isAlive();
        if(stopRequested && threadAlive && state != RendererState.FAILED) {
            state = RendererState.STOPPING;
        }
        return new RendererMetrics(
                RendererBackend.WASAPI,
                state,
                threadAlive,
                enginePeriodFrames,
                endpointBufferFrames,
                filler.renderCycleCount(),
                filler.prebufferCycleCount(),
                filler.requestedPcmBytes(),
                filler.readPcmBytes(),
                filler.silenceBytes(),
                filler.underflowCount(),
                filler.rebufferCount(),
                0L,
                0L,
                filler.currentBufferBytes(),
                filler.minimumBufferBytes(),
                filler.maximumBufferBytes(),
                filler.averageBufferBytes(),
                startedAtNanos,
                stoppedAtNanos,
                filler.failureReason()
        );
    }

    private void runRenderLoop() {
        WasapiStream stream = null;
        boolean nativeStarted = false;
        boolean readinessSucceeded = false;
        Throwable failure = null;
        try {
            stream = streamFactory.open(format, config);
            WasapiStreamInfo info = checkedInfo(stream.info());
            endpointBufferFrames = info.bufferFrames();
            enginePeriodFrames = info.periodFrames();
            byte[] scratch = new byte[info.bufferBytes()];
            publish(stream);
            if(stopRequested) {
                return;
            }

            stream.primeSilence();
            if(stopRequested) {
                return;
            }

            stream.start();
            nativeStarted = true;
            synchronized(lifecycleMonitor) {
                if(!stopRequested) {
                    // Successful native start is the readiness linearization point. A stop that
                    // acquires this monitor later cannot turn that committed startup into a
                    // cancellation, even if the future completion runs just after that stop.
                    startedAtNanos = System.nanoTime();
                    readinessSucceeded = true;
                }
            }
            if(!readinessSucceeded) {
                return;
            }
            readiness.complete(null);

            while(!stopRequested) {
                WasapiWaitResult waitResult = stream.awaitEvent();
                if(waitResult == WasapiWaitResult.STOP_REQUESTED || stopRequested) {
                    break;
                }
                if(waitResult != WasapiWaitResult.AUDIO_READY) {
                    throw new IllegalStateException("Unexpected WASAPI wait result: " + waitResult);
                }

                int writableFrames = stream.writableFrames();
                if(writableFrames < 0 || writableFrames > info.bufferFrames()) {
                    throw new IllegalStateException(
                            "Writable frames outside endpoint buffer: " + writableFrames
                    );
                }
                if(writableFrames == 0) {
                    continue;
                }

                int length = Math.multiplyExact(writableFrames, format.frameSizeBytes());
                transfer(stream, scratch, writableFrames, length);
            }
        } catch(Throwable unexpectedFailure) {
            failure = unexpectedFailure;
        } finally {
            unpublish(stream);
            CancellationException cancelledStartup = !readinessSucceeded && failure == null
                    ? startupCancellation()
                    : null;
            failure = cancelledStartup == null ? failure : cancelledStartup;
            failure = appendFailure(failure, recordedStopSignalFailure());
            if(stream != null) {
                if(nativeStarted) {
                    failure = runCleanup(failure, stream::stop);
                }
                failure = runCleanup(failure, stream::close);
            }
            finish(readinessSucceeded, cancelledStartup, failure);
        }
    }

    private WasapiStreamInfo checkedInfo(WasapiStreamInfo info) {
        WasapiStreamInfo checked = Objects.requireNonNull(
                info,
                "WASAPI stream info must not be null"
        );
        if(checked.frameSizeBytes() != format.frameSizeBytes()) {
            throw new IllegalStateException(
                    "WASAPI stream frame size does not match PCM format: "
                            + checked.frameSizeBytes()
            );
        }
        return checked;
    }

    private void publish(WasapiStream stream) {
        synchronized(lifecycleMonitor) {
            publishedStream = stream;
        }
    }

    private void unpublish(WasapiStream stream) {
        if(stream == null) {
            return;
        }
        synchronized(lifecycleMonitor) {
            if(publishedStream == stream) {
                publishedStream = null;
            }
        }
    }

    private void rememberStopSignalFailure(Throwable failure) {
        if(stopSignalFailure == null) {
            stopSignalFailure = failure;
        } else if(stopSignalFailure != failure) {
            stopSignalFailure.addSuppressed(failure);
        }
    }

    private Throwable recordedStopSignalFailure() {
        synchronized(lifecycleMonitor) {
            return stopSignalFailure;
        }
    }

    private void transfer(
            WasapiStream stream,
            byte[] scratch,
            int writableFrames,
            int length
    ) {
        boolean prepared = false;
        try {
            int readBytes = filler.prepare(scratch, 0, length);
            prepared = true;
            stream.write(scratch, 0, writableFrames, readBytes == 0);
            filler.commit(length, readBytes);
            prepared = false;
        } catch(Throwable failure) {
            if(prepared) {
                filler.fail(failure);
            }
            throw failure;
        }
    }

    private void finish(
            boolean readinessSucceeded,
            CancellationException cancelledStartup,
            Throwable failure
    ) {
        boolean cleanCancellation = cancelledStartup != null
                && cancelledStartup.getSuppressed().length == 0;
        if(failure != null && !cleanCancellation) {
            filler.fail(failure);
        } else {
            filler.markStopping();
            filler.markStopped();
        }

        stoppedAtNanos = System.nanoTime();

        if(cancelledStartup != null) {
            readiness.completeExceptionally(cancelledStartup);
        } else if(failure != null) {
            if(readinessSucceeded) {
                reportRuntimeFailure(failure);
            } else {
                readiness.completeExceptionally(failure);
            }
        }
        termination.complete(null);
    }

    private void reportRuntimeFailure(Throwable failure) {
        try {
            failureListener.accept(failure);
        } catch(RuntimeException | Error listenerFailure) {
            if(listenerFailure != failure) {
                failure.addSuppressed(listenerFailure);
            }
        }
    }

    private static Throwable runCleanup(Throwable primary, Runnable cleanup) {
        try {
            cleanup.run();
        } catch(Throwable cleanupFailure) {
            if(primary == null) {
                return cleanupFailure;
            }
            if(cleanupFailure != primary) {
                primary.addSuppressed(cleanupFailure);
            }
        }
        return primary;
    }

    private static Throwable appendFailure(Throwable primary, Throwable additional) {
        if(additional == null) {
            return primary;
        }
        if(primary == null) {
            return additional;
        }
        if(additional != primary) {
            primary.addSuppressed(additional);
        }
        return primary;
    }

    private static CancellationException startupCancellation() {
        return new CancellationException("WASAPI renderer stopped before becoming ready");
    }
}
