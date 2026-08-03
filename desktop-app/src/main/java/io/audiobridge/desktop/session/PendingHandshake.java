package io.audiobridge.desktop.session;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

public record PendingHandshake(
        long requestSequence,
        CompletableFuture<Void> readiness
) implements HandshakeProgress {
    public PendingHandshake {
        Objects.requireNonNull(readiness, "Renderer readiness must not be null");
    }
}
