package io.audiobridge.desktop.audio.wasapi;

import io.audiobridge.desktop.audio.PcmAudioFormat;

import java.util.Objects;

public record WasapiRendererConfig(
        int targetPeriodFrames,
        int prebufferFrames,
        boolean rebufferOnUnderflow
) {
    public WasapiRendererConfig {
        if(targetPeriodFrames <= 0) {
            throw new IllegalArgumentException(
                    "Target period frames must be positive: " + targetPeriodFrames
            );
        }
        if(prebufferFrames <= 0) {
            throw new IllegalArgumentException(
                    "Prebuffer frames must be positive: " + prebufferFrames
            );
        }
        requireDesktopByteCount("Target period", targetPeriodFrames);
        requireDesktopByteCount("Prebuffer", prebufferFrames);
        if(prebufferFrames < targetPeriodFrames) {
            throw new IllegalArgumentException(
                    "Prebuffer frames must be at least one target period: " + prebufferFrames
            );
        }
    }

    public static WasapiRendererConfig stableDefault() {
        return new WasapiRendererConfig(480, 2_880, true);
    }

    public int targetPeriodBytes(PcmAudioFormat format) {
        PcmAudioFormat checkedFormat = Objects.requireNonNull(format, "PCM format must not be null");
        return Math.multiplyExact(targetPeriodFrames, checkedFormat.frameSizeBytes());
    }

    public int prebufferBytes(PcmAudioFormat format) {
        PcmAudioFormat checkedFormat = Objects.requireNonNull(format, "PCM format must not be null");
        return Math.multiplyExact(prebufferFrames, checkedFormat.frameSizeBytes());
    }

    private static void requireDesktopByteCount(String name, int frames) {
        try {
            Math.multiplyExact(frames, PcmAudioFormat.DESKTOP_PCM.frameSizeBytes());
        } catch(ArithmeticException exception) {
            throw new IllegalArgumentException(
                    name + " byte count exceeds integer range: " + frames + " frames",
                    exception
            );
        }
    }
}
