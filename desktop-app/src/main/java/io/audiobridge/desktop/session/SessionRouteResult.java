package io.audiobridge.desktop.session;

import java.util.Objects;

public final class SessionRouteResult {
    private static final SessionRouteResult NO_RESPONSE =
            new SessionRouteResult(null);

    private final HandshakeProgress handshakeProgress;

    private SessionRouteResult(HandshakeProgress handshakeProgress) {
        this.handshakeProgress = handshakeProgress;
    }

    public static SessionRouteResult noResponse() {
        return NO_RESPONSE;
    }

    public static SessionRouteResult handshake(HandshakeProgress progress) {
        return new SessionRouteResult(Objects.requireNonNull(
                progress,
                "Handshake progress must not be null"
        ));
    }

    public boolean hasHandshakeDecision() {
        return handshakeProgress instanceof HandshakeDecision;
    }

    public boolean hasPendingHandshake() {
        return handshakeProgress instanceof PendingHandshake;
    }

    public HandshakeDecision handshakeDecision() {
        if(!(handshakeProgress instanceof HandshakeDecision decision)) {
            throw new IllegalStateException("Route result has no handshake decision");
        }
        return decision;
    }

    public PendingHandshake pendingHandshake() {
        if(!(handshakeProgress instanceof PendingHandshake pending)) {
            throw new IllegalStateException("Route result has no pending handshake");
        }
        return pending;
    }
}
