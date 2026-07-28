package io.audiobridge.desktop.audio.renderer;

import io.audiobridge.desktop.audio.PcmAudioFormat;

import java.util.Objects;

public record RendererConfig(
        int periodFrames,
        int prebufferFrames,
        boolean rebufferOnUnderflow,
        long maxParkSliceNanos
) {
    public RendererConfig {
        if(periodFrames <= 0) {
            throw new IllegalArgumentException("Period frames must be positive: " + periodFrames);
        }
        if(prebufferFrames < periodFrames) {
            throw new IllegalArgumentException(
                    "Prebuffer frames must be at least one period: " + prebufferFrames
            );
        }
        if(maxParkSliceNanos <= 0) {
            throw new IllegalArgumentException(
                    "Maximum park slice must be positive: " + maxParkSliceNanos
            );
        }
    }

    public static RendererConfig stableDefault() {
        return new RendererConfig(480, 2_880, true, 1_000_000L);
    }

    public int periodBytes(PcmAudioFormat format) {
        PcmAudioFormat checkedFormat = Objects.requireNonNull(format, "PCM format must not be null");
        return Math.multiplyExact(periodFrames, checkedFormat.frameSizeBytes());
    }

    public int prebufferBytes(PcmAudioFormat format) {
        PcmAudioFormat checkedFormat = Objects.requireNonNull(format, "PCM format must not be null");
        return Math.multiplyExact(prebufferFrames, checkedFormat.frameSizeBytes());
    }

    public void validateFor(PcmAudioFormat format, int pipelineCapacityBytes) {
        PcmAudioFormat checkedFormat = Objects.requireNonNull(format, "PCM format must not be null");
        if(pipelineCapacityBytes <= 0) {
            throw new IllegalArgumentException(
                    "Pipeline capacity must be positive: " + pipelineCapacityBytes
            );
        }
        if(pipelineCapacityBytes % checkedFormat.frameSizeBytes() != 0) {
            throw new IllegalArgumentException(
                    "Pipeline capacity must align to " + checkedFormat.frameSizeBytes()
                            + " bytes: " + pipelineCapacityBytes
            );
        }
        if(prebufferBytes(checkedFormat) > pipelineCapacityBytes) {
            throw new IllegalArgumentException(
                    "Prebuffer exceeds pipeline capacity: " + pipelineCapacityBytes
            );
        }
    }
}
