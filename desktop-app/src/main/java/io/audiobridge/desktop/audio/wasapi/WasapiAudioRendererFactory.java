package io.audiobridge.desktop.audio.wasapi;

import io.audiobridge.desktop.audio.pipeline.AudioPipeline;
import io.audiobridge.desktop.audio.renderer.AudioRenderer;
import io.audiobridge.desktop.audio.renderer.AudioRendererFactory;

import java.util.Objects;
import java.util.function.Consumer;

public final class WasapiAudioRendererFactory implements AudioRendererFactory {
    private final WasapiRendererConfig config;
    private final WasapiStreamFactory streamFactory;

    public WasapiAudioRendererFactory() {
        this(WasapiRendererConfig.stableDefault(), new JnaWasapiStreamFactory());
    }

    public WasapiAudioRendererFactory(
            WasapiRendererConfig config,
            WasapiStreamFactory streamFactory
    ) {
        this.config = Objects.requireNonNull(config, "WASAPI renderer config must not be null");
        this.streamFactory = Objects.requireNonNull(
                streamFactory,
                "WASAPI stream factory must not be null"
        );
    }

    @Override
    public AudioRenderer create(
            String sessionId,
            AudioPipeline pipeline,
            Consumer<Throwable> failureListener
    ) {
        return new WasapiAudioRenderer(
                sessionId,
                pipeline,
                config,
                streamFactory,
                failureListener
        );
    }
}
