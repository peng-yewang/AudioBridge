package io.audiobridge.desktop.audio.renderer;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RendererConfigTest {

    @Test
    void stableDefaultsDeriveExactAlignedByteCounts() {
        RendererConfig config = RendererConfig.stableDefault();

        assertAll(
                () -> assertEquals(480, config.periodFrames()),
                () -> assertEquals(2_880, config.prebufferFrames()),
                () -> assertEquals(true, config.rebufferOnUnderflow()),
                () -> assertEquals(1_000_000L, config.maxParkSliceNanos()),
                () -> assertEquals(1_920, config.periodBytes(PcmAudioFormat.DESKTOP_PCM)),
                () -> assertEquals(11_520, config.prebufferBytes(PcmAudioFormat.DESKTOP_PCM)),
                () -> assertDoesNotThrow(() -> config.validateFor(
                        PcmAudioFormat.DESKTOP_PCM, 19_200
                ))
        );
    }

    @Test
    void rejectsInvalidFrameCountsAndParkSlice() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new RendererConfig(0, 480, true, 1L)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new RendererConfig(480, 479, true, 1L)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new RendererConfig(480, 480, true, 0L))
        );
    }

    @Test
    void rejectsByteCountOverflowAndInvalidPipelineCapacity() {
        RendererConfig overflow = new RendererConfig(1_073_741_824, 1_073_741_824, true, 1L);
        RendererConfig prebuffered = new RendererConfig(480, 2_880, true, 1L);

        assertAll(
                () -> assertThrows(ArithmeticException.class,
                        () -> overflow.periodBytes(PcmAudioFormat.DESKTOP_PCM)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> prebuffered.validateFor(PcmAudioFormat.DESKTOP_PCM, 0)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> prebuffered.validateFor(PcmAudioFormat.DESKTOP_PCM, 11_522)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> prebuffered.validateFor(PcmAudioFormat.DESKTOP_PCM, 11_516))
        );
    }
}
