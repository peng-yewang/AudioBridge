package io.audiobridge.desktop.audio.renderer;

@FunctionalInterface
interface RendererClock {
    long nanoTime();
}
