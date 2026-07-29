package io.audiobridge.desktop.session;

import java.util.Objects;

public final class SessionRouteResult {
    private static final SessionRouteResult NO_RESPONSE =
            new SessionRouteResult(null);

    private final HandshakeDecision handshakeDecision;

    private SessionRouteResult(HandshakeDecision handshakeDecision) {
        this.handshakeDecision = handshakeDecision;
    }

    public static SessionRouteResult noResponse() {
        return NO_RESPONSE;
    }

    public static SessionRouteResult handshake(HandshakeDecision decision) {
        return new SessionRouteResult(Objects.requireNonNull(
                decision,
                "Handshake decision must not be null"
        ));
    }

    public boolean hasHandshakeDecision() {
        return handshakeDecision != null;
    }

    public HandshakeDecision handshakeDecision() {
        if(handshakeDecision == null) {
            throw new IllegalStateException("Route result has no handshake decision");
        }
        return handshakeDecision;
    }
}
