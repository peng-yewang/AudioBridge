package io.audiobridge.desktop.audio.renderer;

import io.audiobridge.desktop.audio.pipeline.AudioPipeline;

import java.util.Arrays;
import java.util.Objects;

final class PcmRenderCycle {
    private final AudioPipeline pipeline;
    private final PcmOutput output;
    private final boolean rebufferOnUnderflow;
    private final int periodBytes;
    private final int prebufferBytes;
    private final byte[] periodBuffer;

    private volatile RendererState state = RendererState.NEW;
    private volatile long renderCycleCount;
    private volatile long prebufferCycleCount;
    private volatile long requestedPcmBytes;
    private volatile long readPcmBytes;
    private volatile long silenceBytes;
    private volatile long underflowCount;
    private volatile long rebufferCount;
    private volatile int currentBufferBytes;
    private volatile int minimumBufferBytes = Integer.MAX_VALUE;
    private volatile int maximumBufferBytes;
    private volatile long totalBufferBytes;
    private volatile long bufferSampleCount;
    private volatile String failureReason;

    PcmRenderCycle(AudioPipeline pipeline, RendererConfig config, PcmOutput output) {
        this.pipeline = Objects.requireNonNull(pipeline, "Audio pipeline must not be null");
        RendererConfig checkedConfig = Objects.requireNonNull(
                config,
                "Renderer config must not be null"
        );
        this.output = Objects.requireNonNull(output, "PCM output must not be null");
        checkedConfig.validateFor(this.pipeline.format(), this.pipeline.capacityBytes());
        rebufferOnUnderflow = checkedConfig.rebufferOnUnderflow();
        periodBytes = checkedConfig.periodBytes(this.pipeline.format());
        prebufferBytes = checkedConfig.prebufferBytes(this.pipeline.format());
        periodBuffer = new byte[periodBytes];
    }

    void begin() {
        if(state != RendererState.NEW) {
            throw new IllegalStateException("Render cycle has already begun: " + state);
        }
        state = RendererState.PREBUFFERING;
    }

    void renderPeriod() {
        if(state != RendererState.PREBUFFERING && state != RendererState.RUNNING) {
            throw new IllegalStateException("Cannot render a period while " + state);
        }

        boolean wasPrebuffering = state == RendererState.PREBUFFERING;
        int bufferedBeforeRead = pipeline.bufferedBytes();
        boolean shouldRead = !wasPrebuffering || bufferedBeforeRead >= prebufferBytes;
        int readBytes = 0;
        if(shouldRead) {
            state = RendererState.RUNNING;
            requestedPcmBytes += periodBytes;
            readBytes = pipeline.read(periodBuffer, 0, periodBytes);
        }
        if(readBytes < periodBytes) {
            Arrays.fill(periodBuffer, readBytes, periodBytes, (byte) 0);
        }

        try {
            output.write(periodBuffer, 0, periodBytes);
        } catch(RuntimeException | Error failure) {
            fail(failure);
            throw failure;
        }

        renderCycleCount++;
        readPcmBytes += readBytes;
        silenceBytes += periodBytes - readBytes;
        if(!shouldRead) {
            prebufferCycleCount++;
        } else if(readBytes < periodBytes) {
            underflowCount++;
            if(rebufferOnUnderflow) {
                state = RendererState.PREBUFFERING;
                rebufferCount++;
            }
        }
        recordBufferOccupancy(pipeline.bufferedBytes());
    }

    void markStopping() {
        if(state != RendererState.STOPPED && state != RendererState.FAILED) {
            state = RendererState.STOPPING;
        }
    }

    void markStopped() {
        if(state != RendererState.FAILED) {
            state = RendererState.STOPPED;
        }
    }

    void fail(Throwable failure) {
        Throwable checkedFailure = Objects.requireNonNull(failure, "Failure must not be null");
        failureReason = checkedFailure.toString();
        state = RendererState.FAILED;
    }

    RendererState state() {
        return state;
    }

    long renderCycleCount() {
        return renderCycleCount;
    }

    long prebufferCycleCount() {
        return prebufferCycleCount;
    }

    long requestedPcmBytes() {
        return requestedPcmBytes;
    }

    long readPcmBytes() {
        return readPcmBytes;
    }

    long silenceBytes() {
        return silenceBytes;
    }

    long underflowCount() {
        return underflowCount;
    }

    long rebufferCount() {
        return rebufferCount;
    }

    int currentBufferBytes() {
        return currentBufferBytes;
    }

    int minimumBufferBytes() {
        return bufferSampleCount == 0 ? 0 : minimumBufferBytes;
    }

    int maximumBufferBytes() {
        return maximumBufferBytes;
    }

    double averageBufferBytes() {
        return bufferSampleCount == 0 ? 0.0 : (double) totalBufferBytes / bufferSampleCount;
    }

    String failureReason() {
        return failureReason;
    }

    private void recordBufferOccupancy(int bufferedBytes) {
        currentBufferBytes = bufferedBytes;
        minimumBufferBytes = Math.min(minimumBufferBytes, bufferedBytes);
        maximumBufferBytes = Math.max(maximumBufferBytes, bufferedBytes);
        totalBufferBytes += bufferedBytes;
        bufferSampleCount++;
    }
}
