package io.audiobridge.desktop.audio.renderer;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.desktop.audio.pipeline.AudioPipeline;
import io.audiobridge.protocol.message.AudioPacket;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PcmBufferFillerTest {

    @Test
    void prebufferingWritesSilenceWithoutConsumingPcm() {
        AudioPipeline pipeline = pipeline();
        pipeline.start();
        pipeline.accept(audio(new byte[] {1, 2, 3, 4}));
        PcmBufferFiller filler = new PcmBufferFiller(pipeline, 2, true);
        byte[] destination = new byte[] {9, 9, 9, 9};

        filler.begin();
        int read = filler.prepare(destination, 0, 4);
        filler.commit(4, read);

        assertAll(
                () -> assertEquals(0, read),
                () -> assertArrayEquals(new byte[4], destination),
                () -> assertEquals(4, pipeline.bufferedBytes()),
                () -> assertEquals(RendererState.PREBUFFERING, filler.state()),
                () -> assertEquals(1, filler.prebufferCycleCount()),
                () -> assertEquals(4, filler.silenceBytes())
        );
    }

    @Test
    void readsVariableAlignedRequestSizesAfterPrebuffering() {
        AudioPipeline pipeline = pipeline();
        pipeline.start();
        pipeline.accept(audio(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12}));
        PcmBufferFiller filler = new PcmBufferFiller(pipeline, 2, true);
        byte[] destination = new byte[12];

        filler.begin();
        int firstRead = filler.prepare(destination, 4, 4);
        filler.commit(4, firstRead);
        int secondRead = filler.prepare(destination, 0, 8);
        filler.commit(8, secondRead);

        assertAll(
                () -> assertEquals(4, firstRead),
                () -> assertEquals(8, secondRead),
                () -> assertArrayEquals(
                        new byte[] {5, 6, 7, 8, 9, 10, 11, 12, 0, 0, 0, 0},
                        destination
                ),
                () -> assertEquals(RendererState.RUNNING, filler.state()),
                () -> assertEquals(12, filler.readPcmBytes()),
                () -> assertEquals(12, filler.requestedPcmBytes())
        );
    }

    @Test
    void fullReadDoesNotCountSilenceOrUnderflow() {
        AudioPipeline pipeline = pipeline();
        pipeline.start();
        pipeline.accept(audio(new byte[] {1, 2, 3, 4, 5, 6, 7, 8}));
        PcmBufferFiller filler = new PcmBufferFiller(pipeline, 1, true);
        byte[] destination = new byte[8];

        filler.begin();
        int read = filler.prepare(destination, 0, 8);
        filler.commit(8, read);

        assertAll(
                () -> assertEquals(8, read),
                () -> assertEquals(0, filler.silenceBytes()),
                () -> assertEquals(0, filler.underflowCount()),
                () -> assertEquals(0, filler.rebufferCount()),
                () -> assertEquals(RendererState.RUNNING, filler.state())
        );
    }

    @Test
    void shortReadZeroFillsSuffixAndReentersPrebufferingAfterCommit() {
        AudioPipeline pipeline = pipeline();
        pipeline.start();
        pipeline.accept(audio(patternedPcm(8)));
        PcmBufferFiller filler = new PcmBufferFiller(pipeline, 2, true);
        byte[] destination = new byte[12];

        filler.begin();
        int read = filler.prepare(destination, 0, 12);
        filler.commit(12, read);

        assertAll(
                () -> assertEquals(8, read),
                () -> assertArrayEquals(
                        new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 0, 0, 0, 0},
                        destination
                ),
                () -> assertEquals(RendererState.PREBUFFERING, filler.state()),
                () -> assertEquals(1, filler.underflowCount()),
                () -> assertEquals(1, filler.rebufferCount()),
                () -> assertEquals(4, filler.silenceBytes())
        );
    }

    @Test
    void remainsInPrebufferingUntilTheThresholdIsReachedAfterAnUnderflow() {
        AudioPipeline pipeline = pipeline();
        pipeline.start();
        pipeline.accept(audio(patternedPcm(8)));
        PcmBufferFiller filler = new PcmBufferFiller(pipeline, 2, true);
        byte[] destination = new byte[12];

        filler.begin();
        int firstRead = filler.prepare(destination, 0, 12);
        filler.commit(12, firstRead);
        pipeline.accept(audio(new byte[] {9, 10, 11, 12}));
        int secondRead = filler.prepare(destination, 0, 4);
        filler.commit(4, secondRead);
        pipeline.accept(audio(new byte[] {13, 14, 15, 16}));
        int thirdRead = filler.prepare(destination, 0, 4);
        filler.commit(4, thirdRead);

        assertAll(
                () -> assertEquals(8, firstRead),
                () -> assertEquals(0, secondRead),
                () -> assertEquals(4, thirdRead),
                () -> assertEquals(RendererState.RUNNING, filler.state()),
                () -> assertEquals(1, filler.prebufferCycleCount()),
                () -> assertEquals(1, filler.rebufferCount())
        );
    }

    @Test
    void rejectsUnalignedRanges() {
        PcmBufferFiller filler = new PcmBufferFiller(pipeline(), 1, true);
        filler.begin();
        byte[] destination = new byte[8];

        assertAll(
                () -> assertThrows(
                        IllegalArgumentException.class,
                        () -> filler.prepare(destination, 2, 4)
                ),
                () -> assertThrows(
                        IllegalArgumentException.class,
                        () -> filler.prepare(destination, 0, 2)
                )
        );
    }

    @Test
    void rejectsCommitWithoutAPreparedRange() {
        PcmBufferFiller filler = new PcmBufferFiller(pipeline(), 1, true);
        filler.begin();

        assertThrows(IllegalStateException.class, () -> filler.commit(4, 0));
    }

    @Test
    void rejectsASecondPrepareUntilTheFirstRangeIsCommitted() {
        PcmBufferFiller filler = new PcmBufferFiller(pipeline(), 1, true);
        filler.begin();
        byte[] destination = new byte[4];

        filler.prepare(destination, 0, 4);

        assertThrows(IllegalStateException.class, () -> filler.prepare(destination, 0, 4));
    }

    @Test
    void failureClearsPendingFillAndPreservesTheFirstReason() {
        PcmBufferFiller filler = new PcmBufferFiller(pipeline(), 1, true);
        IllegalStateException firstFailure = new IllegalStateException("first failure");
        filler.begin();
        filler.prepare(new byte[4], 0, 4);

        filler.fail(firstFailure);
        filler.fail(new IllegalArgumentException("later failure"));

        assertAll(
                () -> assertEquals(RendererState.FAILED, filler.state()),
                () -> assertTrue(filler.failureReason().contains("first failure")),
                () -> assertThrows(IllegalStateException.class, () -> filler.commit(4, 0)),
                () -> assertThrows(
                        IllegalStateException.class,
                        () -> filler.prepare(new byte[4], 0, 4)
                )
        );
    }

    @Test
    void recordsPostCommitBufferOccupancyMetrics() {
        AudioPipeline pipeline = pipeline();
        pipeline.start();
        PcmBufferFiller filler = new PcmBufferFiller(pipeline, 2, true);
        byte[] destination = new byte[4];
        filler.begin();

        int firstRead = filler.prepare(destination, 0, 4);
        filler.commit(4, firstRead);
        pipeline.accept(audio(patternedPcm(8)));
        int secondRead = filler.prepare(destination, 0, 4);
        filler.commit(4, secondRead);
        pipeline.accept(audio(patternedPcm(12)));
        int thirdRead = filler.prepare(destination, 0, 4);
        filler.commit(4, thirdRead);

        assertAll(
                () -> assertEquals(3, filler.renderCycleCount()),
                () -> assertEquals(12, filler.currentBufferBytes()),
                () -> assertEquals(0, filler.minimumBufferBytes()),
                () -> assertEquals(12, filler.maximumBufferBytes()),
                () -> assertEquals(16.0 / 3.0, filler.averageBufferBytes())
        );
    }

    @Test
    void reusesTheDestinationArrayAcrossPreparedRanges() {
        AudioPipeline pipeline = pipeline();
        pipeline.start();
        pipeline.accept(audio(new byte[] {1, 2, 3, 4, 5, 6, 7, 8}));
        PcmBufferFiller filler = new PcmBufferFiller(pipeline, 1, false);
        byte[] destination = new byte[4];

        filler.begin();
        int firstRead = filler.prepare(destination, 0, 4);
        filler.commit(4, firstRead);
        byte[] sameDestination = destination;
        int secondRead = filler.prepare(destination, 0, 4);
        filler.commit(4, secondRead);

        assertAll(
                () -> assertSame(sameDestination, destination),
                () -> assertEquals(4, firstRead),
                () -> assertEquals(4, secondRead),
                () -> assertArrayEquals(new byte[] {5, 6, 7, 8}, destination)
        );
    }

    private static AudioPipeline pipeline() {
        return new AudioPipeline(PcmAudioFormat.DESKTOP_PCM, 19_200);
    }

    private static AudioPacket audio(byte[] pcm) {
        return new AudioPacket(1, 1, 48_000, (byte) 2, (short) 20, pcm);
    }

    private static byte[] patternedPcm(int length) {
        byte[] pcm = new byte[length];
        for(int index = 0; index < length; index++) {
            pcm[index] = (byte) (index + 1);
        }
        return pcm;
    }
}
