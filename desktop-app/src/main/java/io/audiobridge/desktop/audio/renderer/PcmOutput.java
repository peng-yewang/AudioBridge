package io.audiobridge.desktop.audio.renderer;

public interface PcmOutput {
    void write(byte[] pcm, int offset, int length);
}
