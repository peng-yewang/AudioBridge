package io.audiobridge.desktop.application;

import io.audiobridge.desktop.audio.renderer.AudioRendererFactory;
import io.audiobridge.desktop.audio.wasapi.JnaWasapiStreamFactory;
import io.audiobridge.desktop.audio.wasapi.WasapiAudioRendererFactory;
import io.audiobridge.desktop.audio.wasapi.WasapiRendererConfig;
import io.audiobridge.desktop.network.AudioServer;
import io.audiobridge.desktop.session.SessionManager;

import java.util.Objects;

public class ApplicationContext {
    private final int port;
    private final AudioRendererFactory rendererFactory;

    private AudioServer audioServer;
    private SessionManager sessionManager;

    public ApplicationContext() {
        this(AudioServer.DEFAULT_PORT);
    }

    public ApplicationContext(int port) {
        this(
                port,
                new WasapiAudioRendererFactory(
                        WasapiRendererConfig.stableDefault(),
                        new JnaWasapiStreamFactory()
                )
        );
    }

    ApplicationContext(int port, AudioRendererFactory rendererFactory) {
        this.port = port;
        this.rendererFactory = Objects.requireNonNull(
                rendererFactory,
                "Audio renderer factory must not be null"
        );
    }

    public void initialize() {
        sessionManager = new SessionManager(rendererFactory);
        audioServer = new AudioServer(sessionManager, port);
    }

    public void start() {
        audioServer.start();
    }

    public void shutdown() {
        if(audioServer != null) {
            audioServer.stop();
        }
    }
}
