package io.audiobridge.desktop.session;

import io.audiobridge.protocol.message.HandshakeResponseStatus;

import java.util.Objects;

public record HandshakeDecision(
        long requestSequence,
        HandshakeResponseStatus status
) implements HandshakeProgress {
    public HandshakeDecision {
        Objects.requireNonNull(status, "Handshake response status must not be null");
    }

    public boolean closeAfterWrite() {
        return status != HandshakeResponseStatus.ACCEPTED;
    }
}
