package io.audiobridge.desktop.audio.renderer;

import io.audiobridge.desktop.audio.pipeline.AudioPipeline;

import java.util.Arrays;
import java.util.Objects;

/**
 * Prepares frame-aligned PCM ranges for renderer backends and accounts for ranges
 * only after a backend successfully transfers them to its endpoint.
 */
public final class PcmBufferFiller {
    private final AudioPipeline pipeline;
    private final int frameSizeBytes;
    private final boolean rebufferOnUnderflow;
    private final int prebufferBytes;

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

    private boolean fillPending;
    private boolean pendingConsumedPipeline;
    private int pendingLength;
    private int pendingReadBytes;

    public PcmBufferFiller(
            AudioPipeline pipeline,
            int prebufferFrames,
            boolean rebufferOnUnderflow
    ) {
        this.pipeline = Objects.requireNonNull(pipeline, "Audio pipeline must not be null");
        if(prebufferFrames <= 0) {
            throw new IllegalArgumentException(
                    "Prebuffer frames must be positive: " + prebufferFrames
            );
        }
        frameSizeBytes = this.pipeline.format().frameSizeBytes();
        prebufferBytes = Math.multiplyExact(prebufferFrames, frameSizeBytes);
        if(prebufferBytes > this.pipeline.capacityBytes()) {
            throw new IllegalArgumentException(
                    "Prebuffer exceeds pipeline capacity: " + this.pipeline.capacityBytes()
            );
        }
        this.rebufferOnUnderflow = rebufferOnUnderflow;
    }

    public void begin() {
        if(state != RendererState.NEW) {
            throw new IllegalStateException("PCM filler has already begun: " + state);
        }
        state = RendererState.PREBUFFERING;
    }

    public int prepare(byte[] destination, int offset, int length) {
        validateAlignedRange(destination, offset, length);
        if(fillPending) {
            throw new IllegalStateException("Previous PCM fill has not been committed");
        }
        if(state != RendererState.PREBUFFERING && state != RendererState.RUNNING) {
            throw new IllegalStateException("Cannot prepare PCM while " + state);
        }

        boolean consume = state == RendererState.RUNNING
                || pipeline.bufferedBytes() >= prebufferBytes;
        int readBytes = consume ? pipeline.read(destination, offset, length) : 0;
        Arrays.fill(destination, offset + readBytes, offset + length, (byte) 0);

        pendingConsumedPipeline = consume;
        pendingLength = length;
        pendingReadBytes = readBytes;
        fillPending = true;
        if(consume) {
            state = RendererState.RUNNING;
        }
        return readBytes;
    }

    public void commit(int length, int readBytes) {
        if(!fillPending) {
            throw new IllegalStateException("No PCM fill is awaiting commit");
        }
        if(length != pendingLength || readBytes != pendingReadBytes) {
            throw new IllegalArgumentException("Committed PCM range does not match the prepared range");
        }

        fillPending = false;
        renderCycleCount++;
        if(pendingConsumedPipeline) {
            requestedPcmBytes += length;
            readPcmBytes += readBytes;
            if(readBytes < length) {
                underflowCount++;
                if(rebufferOnUnderflow) {
                    state = RendererState.PREBUFFERING;
                    rebufferCount++;
                }
            }
        } else {
            prebufferCycleCount++;
        }
        silenceBytes += length - readBytes;
        recordBufferOccupancy(pipeline.bufferedBytes());
    }

    public void fail(Throwable failure) {
        Throwable checkedFailure = Objects.requireNonNull(failure, "Failure must not be null");
        fillPending = false;
        if(failureReason == null) {
            failureReason = checkedFailure.toString();
        }
        state = RendererState.FAILED;
    }

    public void markStopping() {
        if(state != RendererState.STOPPED && state != RendererState.FAILED) {
            state = RendererState.STOPPING;
        }
    }

    public void markStopped() {
        if(state != RendererState.FAILED) {
            state = RendererState.STOPPED;
        }
    }

    public RendererState state() {
        return state;
    }

    public long renderCycleCount() {
        return renderCycleCount;
    }

    public long prebufferCycleCount() {
        return prebufferCycleCount;
    }

    public long requestedPcmBytes() {
        return requestedPcmBytes;
    }

    public long readPcmBytes() {
        return readPcmBytes;
    }

    public long silenceBytes() {
        return silenceBytes;
    }

    public long underflowCount() {
        return underflowCount;
    }

    public long rebufferCount() {
        return rebufferCount;
    }

    public int currentBufferBytes() {
        return currentBufferBytes;
    }

    public int minimumBufferBytes() {
        return bufferSampleCount == 0 ? 0 : minimumBufferBytes;
    }

    public int maximumBufferBytes() {
        return maximumBufferBytes;
    }

    public double averageBufferBytes() {
        return bufferSampleCount == 0 ? 0.0 : (double) totalBufferBytes / bufferSampleCount;
    }

    public String failureReason() {
        return failureReason;
    }

    private void validateAlignedRange(byte[] destination, int offset, int length) {
        Objects.requireNonNull(destination, "PCM destination must not be null");
        if(offset < 0 || length < 0 || offset > destination.length - length) {
            throw new IndexOutOfBoundsException("PCM range is outside its destination");
        }
        if(offset % frameSizeBytes != 0 || length % frameSizeBytes != 0) {
            throw new IllegalArgumentException(
                    "PCM range must align to " + frameSizeBytes + " bytes"
            );
        }
    }

    private void recordBufferOccupancy(int bufferedBytes) {
        currentBufferBytes = bufferedBytes;
        minimumBufferBytes = Math.min(minimumBufferBytes, bufferedBytes);
        maximumBufferBytes = Math.max(maximumBufferBytes, bufferedBytes);
        totalBufferBytes += bufferedBytes;
        bufferSampleCount++;
    }
}
