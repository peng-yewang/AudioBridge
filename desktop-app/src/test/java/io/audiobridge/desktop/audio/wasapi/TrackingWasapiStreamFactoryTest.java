package io.audiobridge.desktop.audio.wasapi;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrackingWasapiStreamFactoryTest {
    private static final WasapiRendererConfig CONFIG = new WasapiRendererConfig(1, 1, false);

    @Test
    void exactToneSequenceAcrossWritesReusesOneRendererFillArrayAndDelegatesEveryCycle() {
        byte[] expectedTone = {1, 2, 3, 4, 5, 6, 7, 8};
        RecordingStream delegateStream = new RecordingStream(1);
        TrackingWasapiStreamFactory factory = factory(delegateStream, expectedTone);
        WasapiStream stream = factory.open(PcmAudioFormat.DESKTOP_PCM, CONFIG);
        byte[] rendererFillArray = {1, 2, 3, 4};

        stream.write(rendererFillArray, 0, 1, false);
        rendererFillArray[0] = 5;
        rendererFillArray[1] = 6;
        rendererFillArray[2] = 7;
        rendererFillArray[3] = 8;
        stream.write(rendererFillArray, 0, 1, false);

        assertEquals(2, delegateStream.writeCount);
        assertArrayEquals(new byte[]{5, 6, 7, 8}, delegateStream.lastPcm);
        assertEquals(expectedTone.length, factory.confirmedToneBytes());
        assertTrue(factory.confirmedNonZeroToneByte());
        assertEquals(2, factory.delegatedWriteCycles());
        assertTrue(factory.reusedOneRendererFillArray());
    }

    @Test
    void corruptedOrAllZeroToneIsRejectedBeforeTheDelegate() {
        byte[] expectedTone = {1, 2, 3, 4, 5, 6, 7, 8};

        for(byte[] invalid : new byte[][]{
                {1, 2, 3, 9, 5, 6, 7, 8},
                new byte[8]
        }) {
            RecordingStream delegateStream = new RecordingStream(2);
            TrackingWasapiStreamFactory factory = factory(delegateStream, expectedTone);
            WasapiStream stream = factory.open(PcmAudioFormat.DESKTOP_PCM, CONFIG);

            assertThrows(AssertionError.class, () -> stream.write(invalid, 0, 2, false));

            assertEquals(0, delegateStream.writeCount);
            assertEquals(0, factory.confirmedToneBytes());
            assertEquals(0, factory.delegatedWriteCycles());
        }
    }

    @Test
    void partialFinalWriteRequiresAZeroSuffixAndConfirmsOnlyToneBytes() {
        byte[] expectedTone = {1, 2, 3, 4};
        RecordingStream invalidDelegate = new RecordingStream(2);
        TrackingWasapiStreamFactory invalidFactory = factory(invalidDelegate, expectedTone);
        WasapiStream invalidStream = invalidFactory.open(PcmAudioFormat.DESKTOP_PCM, CONFIG);

        assertThrows(
                AssertionError.class,
                () -> invalidStream.write(
                        new byte[]{1, 2, 3, 4, 0, 0, 9, 0},
                        0,
                        2,
                        false
                )
        );
        assertEquals(0, invalidDelegate.writeCount);
        assertEquals(0, invalidFactory.confirmedToneBytes());

        byte[] toneWithZeroSuffix = {1, 2, 3, 4, 0, 0, 0, 0};
        RecordingStream validDelegate = new RecordingStream(2);
        TrackingWasapiStreamFactory validFactory = factory(validDelegate, expectedTone);
        WasapiStream validStream = validFactory.open(PcmAudioFormat.DESKTOP_PCM, CONFIG);

        validStream.write(toneWithZeroSuffix, 0, 2, false);

        assertEquals(1, validDelegate.writeCount);
        assertArrayEquals(toneWithZeroSuffix, validDelegate.lastPcm);
        assertEquals(expectedTone.length, validFactory.confirmedToneBytes());
    }

    @Test
    void entirelySilentMustMatchTheWholeWrittenRange() {
        RecordingStream zeroDelegate = new RecordingStream(1);
        TrackingWasapiStreamFactory zeroFactory = factory(zeroDelegate, new byte[0]);
        WasapiStream zeroStream = zeroFactory.open(PcmAudioFormat.DESKTOP_PCM, CONFIG);

        assertThrows(
                AssertionError.class,
                () -> zeroStream.write(new byte[4], 0, 1, false)
        );
        assertEquals(0, zeroDelegate.writeCount);

        RecordingStream toneDelegate = new RecordingStream(1);
        TrackingWasapiStreamFactory toneFactory = factory(
                toneDelegate,
                new byte[]{1, 0, 0, 0}
        );
        WasapiStream toneStream = toneFactory.open(PcmAudioFormat.DESKTOP_PCM, CONFIG);

        assertThrows(
                AssertionError.class,
                () -> toneStream.write(new byte[]{1, 0, 0, 0}, 0, 1, true)
        );
        assertEquals(0, toneDelegate.writeCount);
    }

    private static TrackingWasapiStreamFactory factory(
            RecordingStream stream,
            byte[] expectedTone
    ) {
        return new TrackingWasapiStreamFactory((format, config) -> stream, expectedTone);
    }

    private static final class RecordingStream implements WasapiStream {
        private final WasapiStreamInfo info;
        private int writeCount;
        private byte[] lastPcm;

        private RecordingStream(int bufferFrames) {
            info = new WasapiStreamInfo(bufferFrames, 1, 4);
        }

        @Override
        public WasapiStreamInfo info() {
            return info;
        }

        @Override
        public void primeSilence() {
        }

        @Override
        public void start() {
        }

        @Override
        public WasapiWaitResult awaitEvent() {
            return WasapiWaitResult.STOP_REQUESTED;
        }

        @Override
        public int writableFrames() {
            return info.bufferFrames();
        }

        @Override
        public void write(byte[] pcm, int offset, int frames, boolean entirelySilent) {
            writeCount++;
            lastPcm = Arrays.copyOfRange(pcm, offset, offset + frames * info.frameSizeBytes());
        }

        @Override
        public void stop() {
        }

        @Override
        public void signalStop() {
        }

        @Override
        public void close() {
        }
    }
}
