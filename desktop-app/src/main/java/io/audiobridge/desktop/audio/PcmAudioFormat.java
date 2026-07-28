package io.audiobridge.desktop.audio;

import java.nio.ByteOrder;
import java.util.Objects;

public record PcmAudioFormat(
        int sampleRate,
        int channels,
        int bitDepth,
        boolean signed,
        ByteOrder byteOrder
) {
    public static final PcmAudioFormat DESKTOP_PCM =
            new PcmAudioFormat(48000, 2, 16, true, ByteOrder.LITTLE_ENDIAN);

    public PcmAudioFormat {
        if(sampleRate <= 0) {
            throw new IllegalArgumentException("Sample rate must be positive: " + sampleRate);
        }
        if(channels <= 0) {
            throw new IllegalArgumentException("Channels must be positive: " + channels);
        }
        if(bitDepth <= 0 || bitDepth % Byte.SIZE != 0) {
            throw new IllegalArgumentException(
                    "Bit depth must be a positive whole-byte value: " + bitDepth
            );
        }
        Objects.requireNonNull(byteOrder, "Byte order must not be null");
        try {
            Math.multiplyExact(channels, bitDepth);
        } catch(ArithmeticException e) {
            throw new IllegalArgumentException("Sample-frame size exceeds integer range", e);
        }
    }

    public int frameSizeBytes() {
        return Math.multiplyExact(channels, bitDepth) / Byte.SIZE;
    }
}
