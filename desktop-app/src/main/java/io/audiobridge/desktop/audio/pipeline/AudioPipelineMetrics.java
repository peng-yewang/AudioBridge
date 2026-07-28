package io.audiobridge.desktop.audio.pipeline;

import io.audiobridge.desktop.audio.buffer.PcmRingBufferMetrics;

public record AudioPipelineMetrics(
        boolean running,
        long acceptedPacketCount,
        long rejectedPacketCount,
        long lastSequence,
        long lastTimestampMicros,
        PcmRingBufferMetrics buffer
) {
}
