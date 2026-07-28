package io.audiobridge.desktop.audio;

import org.junit.jupiter.api.Test;

import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PcmAudioFormatTest {

    @Test
    void desktopFormatDescribesFourBytePcmSampleFrames() {
        PcmAudioFormat format = PcmAudioFormat.DESKTOP_PCM;

        assertAll(
                () -> assertEquals(48000, format.sampleRate()),
                () -> assertEquals(2, format.channels()),
                () -> assertEquals(16, format.bitDepth()),
                () -> assertTrue(format.signed()),
                () -> assertEquals(ByteOrder.LITTLE_ENDIAN, format.byteOrder()),
                () -> assertEquals(4, format.frameSizeBytes())
        );
    }

    @Test
    void rejectsFormatsThatCannotProduceValidWholeByteSampleFrames() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new PcmAudioFormat(0, 2, 16, true, ByteOrder.LITTLE_ENDIAN)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new PcmAudioFormat(48000, 0, 16, true, ByteOrder.LITTLE_ENDIAN)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new PcmAudioFormat(48000, 2, 0, true, ByteOrder.LITTLE_ENDIAN)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new PcmAudioFormat(48000, 2, 12, true, ByteOrder.LITTLE_ENDIAN)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new PcmAudioFormat(48000, Integer.MAX_VALUE, 16, true, ByteOrder.LITTLE_ENDIAN)),
                () -> assertThrows(NullPointerException.class,
                        () -> new PcmAudioFormat(48000, 2, 16, true, null))
        );
    }
}
