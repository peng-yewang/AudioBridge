package io.audiobridge.desktop.audio.renderer;

import java.util.concurrent.CompletableFuture;

public interface AudioRenderer {
    void start();

    CompletableFuture<Void> stop();

    CompletableFuture<Void> termination();

    RendererMetrics metrics();
}
