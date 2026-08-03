package io.audiobridge.desktop.audio.renderer;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.desktop.audio.pipeline.AudioPipeline;
import io.audiobridge.protocol.message.AudioPacket;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimulatedAudioRendererCycleTest {

    @Test
    void reachesRunningAtExactPrebufferAndRendersOnePeriod() {
        Fixture fixture = fixture();
        fixture.pipeline().start();
        fixture.pipeline().accept(audio(patternedPcm(11_520)));
        fixture.cycle().begin();

        fixture.cycle().renderPeriod();

        assertEquals(RendererState.RUNNING, fixture.cycle().state());
        assertEquals(1_920, fixture.cycle().readPcmBytes());
        assertArrayEquals(firstPatternedPeriod(), fixture.output().lastPeriod());
    }

    @Test
    void simulatedMetricsIdentifyTheBackendAndFixedEndpointShape() {
        RendererConfig config = new RendererConfig(480, 480, true, 1_000_000L);
        SimulatedAudioRenderer renderer = new SimulatedAudioRenderer(
                "metric-backend",
                pipeline(),
                config,
                new DiscardingPcmOutput(),
                JitterSource.none(),
                ignored -> {}
        );

        RendererMetrics metrics = renderer.metrics();

        assertAll(
                () -> assertEquals(RendererBackend.SIMULATED, metrics.backend()),
                () -> assertEquals(480, metrics.enginePeriodFrames()),
                () -> assertEquals(480, metrics.endpointBufferFrames())
        );
    }

    @Test
    void shortReadZeroFillsSuffixAndReentersPrebuffering() {
        Fixture fixture = fixture(new RendererConfig(480, 480, true, 1_000_000L));
        fixture.pipeline().start();
        fixture.pipeline().accept(audio(patternedPcm(1_920)));
        fixture.cycle().begin();
        fixture.cycle().renderPeriod();
        fixture.pipeline().accept(audio(new byte[]{9, 8, 7, 6}));

        fixture.cycle().renderPeriod();

        byte[] expected = new byte[1_920];
        expected[0] = 9;
        expected[1] = 8;
        expected[2] = 7;
        expected[3] = 6;
        assertAll(
                () -> assertArrayEquals(expected, fixture.output().lastPeriod()),
                () -> assertEquals(RendererState.PREBUFFERING, fixture.cycle().state()),
                () -> assertEquals(1, fixture.cycle().underflowCount()),
                () -> assertEquals(1, fixture.cycle().rebufferCount()),
                () -> assertEquals(1_924, fixture.cycle().readPcmBytes()),
                () -> assertEquals(1_916, fixture.cycle().silenceBytes())
        );
    }

    @Test
    void belowThresholdWritesAFullSilentPeriodWithoutConsumingPcm() {
        Fixture fixture = fixture();
        fixture.pipeline().start();
        fixture.pipeline().accept(audio(patternedPcm(11_516)));
        fixture.cycle().begin();

        fixture.cycle().renderPeriod();

        assertAll(
                () -> assertArrayEquals(new byte[1_920], fixture.output().lastPeriod()),
                () -> assertEquals(11_516, fixture.pipeline().bufferedBytes()),
                () -> assertEquals(RendererState.PREBUFFERING, fixture.cycle().state()),
                () -> assertEquals(1, fixture.cycle().renderCycleCount()),
                () -> assertEquals(1, fixture.cycle().prebufferCycleCount()),
                () -> assertEquals(0, fixture.cycle().requestedPcmBytes()),
                () -> assertEquals(0, fixture.cycle().readPcmBytes()),
                () -> assertEquals(1_920, fixture.cycle().silenceBytes()),
                () -> assertEquals(0, fixture.cycle().underflowCount())
        );
    }

    @Test
    void emptyRunningReadWritesSilenceAndCountsOneUnderflow() {
        Fixture fixture = fixture(new RendererConfig(1, 1, true, 1_000_000L));
        fixture.pipeline().start();
        fixture.pipeline().accept(audio(new byte[]{1, 2, 3, 4}));
        fixture.cycle().begin();
        fixture.cycle().renderPeriod();

        fixture.cycle().renderPeriod();

        assertAll(
                () -> assertArrayEquals(new byte[4], fixture.output().lastPeriod()),
                () -> assertEquals(RendererState.PREBUFFERING, fixture.cycle().state()),
                () -> assertEquals(8, fixture.cycle().requestedPcmBytes()),
                () -> assertEquals(4, fixture.cycle().readPcmBytes()),
                () -> assertEquals(4, fixture.cycle().silenceBytes()),
                () -> assertEquals(1, fixture.cycle().underflowCount()),
                () -> assertEquals(1, fixture.cycle().rebufferCount())
        );
    }

    @Test
    void outputAlwaysReceivesTheExactConfiguredPeriodRange() {
        Fixture fixture = fixture();
        fixture.cycle().begin();

        fixture.cycle().renderPeriod();

        assertAll(
                () -> assertEquals(0, fixture.output().lastOffset()),
                () -> assertEquals(1_920, fixture.output().lastLength()),
                () -> assertEquals(1_920, fixture.output().lastPeriod().length)
        );
    }

    @Test
    void shortReadStaysRunningWhenRebufferingIsDisabled() {
        Fixture fixture = fixture(new RendererConfig(480, 480, false, 1_000_000L));
        fixture.pipeline().start();
        fixture.pipeline().accept(audio(patternedPcm(1_924)));
        fixture.cycle().begin();
        fixture.cycle().renderPeriod();

        fixture.cycle().renderPeriod();

        assertAll(
                () -> assertEquals(RendererState.RUNNING, fixture.cycle().state()),
                () -> assertEquals(1, fixture.cycle().underflowCount()),
                () -> assertEquals(0, fixture.cycle().rebufferCount())
        );
    }

    @Test
    void outputExceptionMarksTheCycleFailedAndPropagatesTheCause() {
        AudioPipeline pipeline = pipeline();
        IllegalStateException failure = new IllegalStateException("output failed");
        PcmRenderCycle cycle = new PcmRenderCycle(
                pipeline,
                new RendererConfig(480, 480, true, 1_000_000L),
                (pcm, offset, length) -> {
                    throw failure;
                }
        );
        pipeline.start();
        pipeline.accept(audio(patternedPcm(1_920)));
        cycle.begin();

        IllegalStateException thrown = assertThrows(
                IllegalStateException.class,
                cycle::renderPeriod
        );

        assertAll(
                () -> assertSame(failure, thrown),
                () -> assertEquals(RendererState.FAILED, cycle.state()),
                () -> assertTrue(cycle.failureReason().contains("output failed"))
        );
    }

    @Test
    void tracksPostCycleMinimumMaximumAndArithmeticMeanOccupancy() {
        Fixture fixture = fixture(new RendererConfig(1, 2, true, 1_000_000L));
        fixture.pipeline().start();
        fixture.cycle().begin();
        fixture.cycle().renderPeriod();
        fixture.pipeline().accept(audio(patternedPcm(8)));
        fixture.cycle().renderPeriod();
        fixture.pipeline().accept(audio(patternedPcm(12)));

        fixture.cycle().renderPeriod();

        assertAll(
                () -> assertEquals(12, fixture.cycle().currentBufferBytes()),
                () -> assertEquals(0, fixture.cycle().minimumBufferBytes()),
                () -> assertEquals(12, fixture.cycle().maximumBufferBytes()),
                () -> assertEquals(16.0 / 3.0, fixture.cycle().averageBufferBytes())
        );
    }

    @Test
    void reusesTheIdenticalPeriodArrayAcrossCycles() {
        Fixture fixture = fixture();
        fixture.cycle().begin();

        fixture.cycle().renderPeriod();
        fixture.cycle().renderPeriod();
        fixture.cycle().renderPeriod();

        assertAll(
                () -> assertEquals(3, fixture.output().periodReferences().size()),
                () -> assertSame(
                        fixture.output().periodReferences().get(0),
                        fixture.output().periodReferences().get(1)
                ),
                () -> assertSame(
                        fixture.output().periodReferences().get(0),
                        fixture.output().periodReferences().get(2)
                )
        );
    }

    private static Fixture fixture() {
        return fixture(RendererConfig.stableDefault());
    }

    private static Fixture fixture(RendererConfig config) {
        AudioPipeline pipeline = pipeline();
        RecordingPcmOutput output = new RecordingPcmOutput();
        return new Fixture(pipeline, output, new PcmRenderCycle(pipeline, config, output));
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
            pcm[index] = (byte) (index % 127 + 1);
        }
        return pcm;
    }

    private static byte[] firstPatternedPeriod() {
        return patternedPcm(1_920);
    }

    private record Fixture(
            AudioPipeline pipeline,
            RecordingPcmOutput output,
            PcmRenderCycle cycle
    ) {}

    private static final class RecordingPcmOutput implements PcmOutput {
        private final List<byte[]> periodReferences = new ArrayList<>();
        private byte[] lastPeriod;
        private int lastOffset;
        private int lastLength;

        @Override
        public void write(byte[] pcm, int offset, int length) {
            periodReferences.add(pcm);
            lastPeriod = Arrays.copyOfRange(pcm, offset, offset + length);
            lastOffset = offset;
            lastLength = length;
        }

        private List<byte[]> periodReferences() {
            return periodReferences;
        }

        private byte[] lastPeriod() {
            return lastPeriod;
        }

        private int lastOffset() {
            return lastOffset;
        }

        private int lastLength() {
            return lastLength;
        }
    }
}
