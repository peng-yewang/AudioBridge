package io.audiobridge.desktop.audio.renderer;

import io.audiobridge.desktop.audio.pipeline.AudioPipeline;

import java.util.Objects;

final class PcmRenderCycle {
    private final PcmOutput output;
    private final int periodBytes;
    private final byte[] periodBuffer;
    private final PcmBufferFiller filler;

    PcmRenderCycle(
            AudioPipeline pipeline,
            RendererConfig config,
            PcmOutput output
    ) {
        AudioPipeline checkedPipeline = Objects.requireNonNull(
                pipeline,
                "Audio pipeline must not be null"
        );
        RendererConfig checkedConfig = Objects.requireNonNull(
                config,
                "Renderer config must not be null"
        );
        this.output = Objects.requireNonNull(output, "PCM output must not be null");
        checkedConfig.validateFor(checkedPipeline.format(), checkedPipeline.capacityBytes());
        periodBytes = checkedConfig.periodBytes(checkedPipeline.format());
        periodBuffer = new byte[periodBytes];
        filler = new PcmBufferFiller(
                checkedPipeline,
                checkedConfig.prebufferFrames(),
                checkedConfig.rebufferOnUnderflow()
        );
    }

    void begin() {
        filler.begin();
    }

    void renderPeriod() {
        int readBytes = filler.prepare(periodBuffer, 0, periodBytes);

        try {
            output.write(periodBuffer, 0, periodBytes);
        } catch(RuntimeException | Error failure) {
            fail(failure);
            throw failure;
        }
        filler.commit(periodBytes, readBytes);
    }

    void markStopping() {
        filler.markStopping();
    }

    void markStopped() {
        filler.markStopped();
    }

    void fail(Throwable failure) {
        filler.fail(failure);
    }

    RendererState state() {
        return filler.state();
    }

    long renderCycleCount() {
        return filler.renderCycleCount();
    }

    long prebufferCycleCount() {
        return filler.prebufferCycleCount();
    }

    long requestedPcmBytes() {
        return filler.requestedPcmBytes();
    }

    long readPcmBytes() {
        return filler.readPcmBytes();
    }

    long silenceBytes() {
        return filler.silenceBytes();
    }

    long underflowCount() {
        return filler.underflowCount();
    }

    long rebufferCount() {
        return filler.rebufferCount();
    }

    int currentBufferBytes() {
        return filler.currentBufferBytes();
    }

    int minimumBufferBytes() {
        return filler.minimumBufferBytes();
    }

    int maximumBufferBytes() {
        return filler.maximumBufferBytes();
    }

    double averageBufferBytes() {
        return filler.averageBufferBytes();
    }

    String failureReason() {
        return filler.failureReason();
    }
}
