package io.audiobridge.desktop.audio.renderer;

import io.audiobridge.desktop.audio.buffer.PcmRingBufferMetrics;
import io.audiobridge.desktop.audio.pipeline.AudioPipelineMetrics;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RendererBenchmarkReportTest {
    @Test
    void formatsExplicitMetricAndJvmSamplesWithStableLabels() {
        RendererMetrics rendererMetrics = new RendererMetrics(
                RendererBackend.SIMULATED,
                RendererState.STOPPED,
                false,
                480,
                480,
                7,
                2,
                5_000,
                4_096,
                904,
                3,
                2,
                1,
                100,
                64,
                32,
                96,
                64.5,
                1,
                2,
                null
        );
        AudioPipelineMetrics pipelineMetrics = new AudioPipelineMetrics(
                false,
                11,
                1,
                10,
                20,
                new PcmRingBufferMetrics(
                        19_200,
                        64,
                        6_000,
                        4_096,
                        9,
                        128,
                        64,
                        3,
                        1_024
                )
        );
        List<Long> usedHeapSamples = new ArrayList<>(List.of(1_000L, 1_064L, 1_132L));
        RendererBenchmarkReport report = new RendererBenchmarkReport(
                1_234_000_000L,
                rendererMetrics,
                pipelineMetrics,
                1_000,
                1_132,
                usedHeapSamples,
                7,
                9
        );
        usedHeapSamples.set(0, 9_999L);

        assertEquals(
                """
                renderer-benchmark
                elapsed.ms=1234
                pcm.rendered.bytes=5000
                pcm.read.bytes=4096
                pcm.silence.bytes=904
                renderer.underflow.count=3
                renderer.rebuffer.count=2
                ring.overflow.count=9
                ring.overflow.dropped.bytes=128
                ring.contention.dropped.bytes=64
                buffer.bytes.min.mean.max=32/64.50/96
                jvm.heap.delta.bytes=132
                jvm.heap.samples.bytes=1000,1064,1132
                jvm.threads.delta=2""",
                report.format()
        );
    }
}
