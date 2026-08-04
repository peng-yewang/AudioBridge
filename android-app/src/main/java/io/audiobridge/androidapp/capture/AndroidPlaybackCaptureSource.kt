package io.audiobridge.androidapp.capture

import android.Manifest
import android.media.projection.MediaProjection
import androidx.annotation.RequiresPermission

class AndroidPlaybackCaptureSource(
    private val audioRecord: AudioRecordFacade,
) : PlaybackCaptureSource {
    private var startAttempted = false
    private var started = false
    private var stopAttempted = false
    private var closed = false

    @Synchronized
    override fun start() {
        ensure(!closed, "Playback capture source is closed")
        ensure(!startAttempted, "Playback capture can only be started once")
        startAttempted = true
        ensure(audioRecord.initialized, "AudioRecord is not initialized")

        try {
            audioRecord.startRecording()
            started = true
        } catch (failure: Throwable) {
            throw CaptureException("Unable to start playback capture", failure)
        }
    }

    @Synchronized
    override fun read(destination: ByteArray, offset: Int, length: Int): Int {
        validateReadArguments(destination, offset, length)
        ensure(!closed && started, "Playback capture is not started")

        val result = try {
            audioRecord.readBlocking(destination, offset, length)
        } catch (failure: Throwable) {
            throw CaptureException("Playback capture read failed", failure)
        }
        if (result < 0) {
            throw CaptureException("AudioRecord read failed with code $result")
        }
        if (result > length) {
            throw CaptureException("AudioRecord read exceeded requested length: $result > $length")
        }
        if (result % PCM_FRAME_BYTES != 0) {
            throw CaptureException("AudioRecord returned a non-frame-aligned byte count: $result")
        }
        return result
    }

    @Synchronized
    override fun stop() {
        if (closed || !started || stopAttempted) return
        stopActiveRecording()
    }

    @Synchronized
    override fun close() {
        if (closed) return

        var failure: CaptureException? = null
        if (started && !stopAttempted) {
            try {
                stopActiveRecording()
            } catch (stopFailure: CaptureException) {
                failure = stopFailure
            }
        }

        try {
            audioRecord.release()
        } catch (releaseFailure: Throwable) {
            val wrappedReleaseFailure = CaptureException("Unable to release AudioRecord", releaseFailure)
            if (failure == null) {
                failure = wrappedReleaseFailure
            } else {
                failure.addSuppressed(wrappedReleaseFailure)
            }
        } finally {
            closed = true
            started = false
        }

        failure?.let { throw it }
    }

    private fun stopActiveRecording() {
        stopAttempted = true
        started = false
        try {
            audioRecord.stop()
        } catch (failure: Throwable) {
            throw CaptureException("Unable to stop playback capture", failure)
        }
    }

    private fun validateReadArguments(destination: ByteArray, offset: Int, length: Int) {
        require(offset >= 0) { "Read offset must not be negative" }
        require(length >= 0) { "Read length must not be negative" }
        require(offset <= destination.size && length <= destination.size - offset) {
            "Read range exceeds destination"
        }
        require(offset % PCM_FRAME_BYTES == 0) { "Read offset must be aligned to $PCM_FRAME_BYTES-byte PCM frames" }
        require(length % PCM_FRAME_BYTES == 0) { "Read length must be aligned to $PCM_FRAME_BYTES-byte PCM frames" }
    }

    private fun ensure(condition: Boolean, message: String) {
        if (!condition) throw CaptureException(message)
    }

    companion object {
        private const val PCM_FRAME_BYTES = 4

        @RequiresPermission(Manifest.permission.RECORD_AUDIO)
        fun create(mediaProjection: MediaProjection): PlaybackCaptureSource =
            AndroidPlaybackCaptureSource(FrameworkAudioRecordFacade.create(mediaProjection))
    }
}
