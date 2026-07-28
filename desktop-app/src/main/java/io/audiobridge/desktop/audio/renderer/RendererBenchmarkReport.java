package io.audiobridge.desktop.audio.renderer;

import io.audiobridge.desktop.audio.buffer.PcmRingBufferMetrics;
import io.audiobridge.desktop.audio.pipeline.AudioPipelineMetrics;

import java.util.Locale;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

public record RendererBenchmarkReport(
        long elapsedNanos,
        RendererMetrics rendererMetrics,
        AudioPipelineMetrics pipelineMetrics,
        long initialUsedHeapBytes,
        long finalUsedHeapBytes,
        List<Long> usedHeapSamples,
        int initialThreadCount,
        int finalThreadCount
) {
    public RendererBenchmarkReport {
        usedHeapSamples = List.copyOf(usedHeapSamples);
    }

    public String format() {
        PcmRingBufferMetrics bufferMetrics = pipelineMetrics.buffer();
        long renderedBytes = Math.addExact(
                rendererMetrics.readPcmBytes(),
                rendererMetrics.silenceBytes()
        );
        String heapSamples = usedHeapSamples.stream()
                .map(String::valueOf)
                .collect(Collectors.joining(","));
        return String.format(
                Locale.ROOT,
                """
                renderer-benchmark
                elapsed.ms=%d
                pcm.rendered.bytes=%d
                pcm.read.bytes=%d
                pcm.silence.bytes=%d
                renderer.underflow.count=%d
                renderer.rebuffer.count=%d
                ring.overflow.count=%d
                ring.overflow.dropped.bytes=%d
                ring.contention.dropped.bytes=%d
                buffer.bytes.min.mean.max=%d/%.2f/%d
                jvm.heap.delta.bytes=%d
                jvm.heap.samples.bytes=%s
                jvm.threads.delta=%d""",
                TimeUnit.NANOSECONDS.toMillis(elapsedNanos),
                renderedBytes,
                rendererMetrics.readPcmBytes(),
                rendererMetrics.silenceBytes(),
                rendererMetrics.underflowCount(),
                rendererMetrics.rebufferCount(),
                bufferMetrics.overflowCount(),
                bufferMetrics.overflowDroppedBytes(),
                bufferMetrics.contentionDroppedBytes(),
                rendererMetrics.minimumBufferBytes(),
                rendererMetrics.averageBufferBytes(),
                rendererMetrics.maximumBufferBytes(),
                finalUsedHeapBytes - initialUsedHeapBytes,
                heapSamples,
                finalThreadCount - initialThreadCount
        );
    }

}
