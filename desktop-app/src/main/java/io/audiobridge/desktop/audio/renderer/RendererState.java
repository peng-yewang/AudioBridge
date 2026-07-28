package io.audiobridge.desktop.audio.renderer;

public enum RendererState {
    NEW,
    PREBUFFERING,
    RUNNING,
    STOPPING,
    STOPPED,
    FAILED
}
