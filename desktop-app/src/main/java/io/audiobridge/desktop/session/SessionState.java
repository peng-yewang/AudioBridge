package io.audiobridge.desktop.session;

public enum SessionState {
    CONNECTED,
    NEGOTIATING,
    READY,
    STREAMING,
    CLOSING,
    CLOSED,
    FAILED
}
