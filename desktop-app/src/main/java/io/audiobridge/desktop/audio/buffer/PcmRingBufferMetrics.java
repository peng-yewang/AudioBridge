package io.audiobridge.desktop.audio.buffer;

public record PcmRingBufferMetrics(
        int capacityBytes,
        int bufferedBytes,
        long totalWrittenBytes,
        long totalReadBytes,
        long overflowCount,
        long overflowDroppedBytes,
        long contentionDroppedBytes,
        long underflowCount,
        int highWatermarkBytes
) {
}
