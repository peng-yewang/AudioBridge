package io.audiobridge.androidapp.capture

/** Supplies PCM frames from the device playback mix. */
interface PlaybackCaptureSource : AutoCloseable {
    /** Begins the single capture session. */
    fun start()

    /** Blocks until the recorder produces PCM bytes, an error occurs, or zero bytes are available. */
    fun read(destination: ByteArray, offset: Int, length: Int): Int

    /** Stops an active capture session. */
    fun stop()

    /** Stops an active session and releases the underlying recorder. */
    override fun close()
}
