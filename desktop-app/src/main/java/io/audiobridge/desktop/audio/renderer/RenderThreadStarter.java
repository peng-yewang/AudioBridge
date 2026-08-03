package io.audiobridge.desktop.audio.renderer;

@FunctionalInterface
public interface RenderThreadStarter {
    void start(Thread thread);
}
