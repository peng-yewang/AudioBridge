package io.audiobridge.desktop.audio.renderer;

public final class DiscardingPcmOutput implements PcmOutput {
    @Override
    public void write(byte[] pcm, int offset, int length) {
        // Intentionally discard the simulated device period without retaining it.
    }
}
