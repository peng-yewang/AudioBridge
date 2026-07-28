package io.audiobridge.desktop.audio.renderer;

import io.audiobridge.desktop.audio.pipeline.AudioPipeline;

import java.util.function.Consumer;

@FunctionalInterface
public interface AudioRendererFactory {
    AudioRenderer create(
            String sessionId,
            AudioPipeline pipeline,
            Consumer<Throwable> failureListener
    );
}
