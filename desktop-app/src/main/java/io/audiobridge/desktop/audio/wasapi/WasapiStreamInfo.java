package io.audiobridge.desktop.audio.wasapi;

public record WasapiStreamInfo(
        int bufferFrames,
        int periodFrames,
        int frameSizeBytes
) {
    public WasapiStreamInfo {
        requirePositive("Buffer frames", bufferFrames);
        requirePositive("Period frames", periodFrames);
        requirePositive("Frame size bytes", frameSizeBytes);
        checkedByteCount("Buffer byte count exceeds integer range", bufferFrames, frameSizeBytes);
        checkedByteCount("Period byte count exceeds integer range", periodFrames, frameSizeBytes);
    }

    public int bufferBytes() {
        return Math.multiplyExact(bufferFrames, frameSizeBytes);
    }

    public int periodBytes() {
        return Math.multiplyExact(periodFrames, frameSizeBytes);
    }

    private static void requirePositive(String name, int value) {
        if(value <= 0) {
            throw new IllegalArgumentException(name + " must be positive: " + value);
        }
    }

    private static void checkedByteCount(String message, int frames, int bytesPerFrame) {
        try {
            Math.multiplyExact(frames, bytesPerFrame);
        } catch(ArithmeticException exception) {
            throw new IllegalArgumentException(message, exception);
        }
    }
}
