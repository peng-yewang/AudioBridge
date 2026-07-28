package io.audiobridge.desktop.audio.renderer;

public record RendererMetrics(
        RendererState state,
        boolean threadAlive,
        long renderCycleCount,
        long prebufferCycleCount,
        long requestedPcmBytes,
        long readPcmBytes,
        long silenceBytes,
        long underflowCount,
        long rebufferCount,
        long deadlineMissCount,
        long maximumDeadlineLatenessNanos,
        int currentBufferBytes,
        int minimumBufferBytes,
        int maximumBufferBytes,
        double averageBufferBytes,
        long startedAtNanos,
        long stoppedAtNanos,
        String failureReason
) {}
