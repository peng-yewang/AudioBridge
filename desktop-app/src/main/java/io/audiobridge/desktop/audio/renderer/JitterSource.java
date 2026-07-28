package io.audiobridge.desktop.audio.renderer;

@FunctionalInterface
public interface JitterSource {
    long delayNanos(long cycleIndex);

    static JitterSource none() {
        return ignored -> 0L;
    }
}
