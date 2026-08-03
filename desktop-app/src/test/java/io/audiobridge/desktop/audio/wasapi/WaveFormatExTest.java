package io.audiobridge.desktop.audio.wasapi;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

class WaveFormatExTest {

    @Test
    void desktopWaveFormatHasExactNativeLayoutAndValues() {
        WaveFormatEx format = WaveFormatEx.desktopPcm();
        format.write();

        assertAll(
                () -> assertEquals(18, format.size()),
                () -> assertEquals(1, Short.toUnsignedInt(format.wFormatTag)),
                () -> assertEquals(2, Short.toUnsignedInt(format.nChannels)),
                () -> assertEquals(48_000, format.nSamplesPerSec),
                () -> assertEquals(192_000, format.nAvgBytesPerSec),
                () -> assertEquals(4, Short.toUnsignedInt(format.nBlockAlign)),
                () -> assertEquals(16, Short.toUnsignedInt(format.wBitsPerSample)),
                () -> assertEquals(0, Short.toUnsignedInt(format.cbSize))
        );
    }
}
