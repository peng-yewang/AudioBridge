package io.audiobridge.desktop.audio.renderer;

import java.util.concurrent.CompletableFuture;

public interface AudioRenderer {
    CompletableFuture<Void> start();

    CompletableFuture<Void> stop();

    CompletableFuture<Void> termination();

    RendererMetrics metrics();
}
