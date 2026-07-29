package io.audiobridge.desktop.audio.wasapi;

/**
 * An initialized WASAPI render stream owned by one renderer thread.
 *
 * <p>All methods except {@link #signalStop()} are thread-confined to the renderer thread that
 * opened the stream. {@code signalStop()} is the sole cross-thread operation and must wake a
 * renderer blocked in {@link #awaitEvent()}.</p>
 */
public interface WasapiStream extends AutoCloseable {
    WasapiStreamInfo info();

    void primeSilence();

    void start();

    WasapiWaitResult awaitEvent();

    int writableFrames();

    void write(byte[] pcm, int offset, int frames, boolean entirelySilent);

    void stop();

    void signalStop();

    @Override
    void close();
}
