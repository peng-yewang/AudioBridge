package io.audiobridge.androidapp.capture

import android.Manifest
import android.media.projection.MediaProjection
import androidx.annotation.RequiresPermission
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class AndroidPlaybackCaptureSource(
    private val audioRecord: AudioRecordFacade,
) : PlaybackCaptureSource {
    private val lifecycleLock = Any()
    private val stateLock = ReentrantLock()
    private val readsFinished = stateLock.newCondition()
    private var startAttempted = false
    private var started = false
    private var stopAttempted = false
    private var closing = false
    private var closed = false
    private var inFlightReads = 0

    override fun start() {
        synchronized(lifecycleLock) {
            stateLock.withLock {
                ensure(!closing && !closed, "Playback capture source is closed")
                ensure(!startAttempted, "Playback capture can only be started once")
                startAttempted = true
            }
            ensure(audioRecord.initialized, "AudioRecord is not initialized")

            try {
                audioRecord.startRecording()
                stateLock.withLock {
                    started = true
                }
            } catch (failure: Throwable) {
                throw CaptureException("Unable to start playback capture", failure)
            }
        }
    }

    override fun read(destination: ByteArray, offset: Int, length: Int): Int {
        validateReadArguments(destination, offset, length)
        stateLock.withLock {
            ensure(!closing && !closed && started, "Playback capture is not started")
            inFlightReads++
        }

        val result = try {
            audioRecord.readBlocking(destination, offset, length)
        } catch (failure: Throwable) {
            throw CaptureException("Playback capture read failed", failure)
        } finally {
            stateLock.withLock {
                inFlightReads--
                check(inFlightReads >= 0) { "In-flight read count became negative" }
                if (inFlightReads == 0) readsFinished.signalAll()
            }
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

    override fun stop() {
        synchronized(lifecycleLock) {
            stopActiveRecordingIfNeeded()?.let { throw it }
        }
    }

    override fun close() {
        synchronized(lifecycleLock) {
            val shouldClose = stateLock.withLock {
                if (closed) {
                    false
                } else {
                    closing = true
                    true
                }
            }
            if (!shouldClose) return

            var failure = stopActiveRecordingIfNeeded()
            val waitFailure = waitForInFlightReads()
            if (waitFailure != null) failure = combineFailures(failure, waitFailure)

            try {
                audioRecord.release()
            } catch (releaseFailure: Throwable) {
                failure = combineFailures(
                    failure,
                    CaptureException("Unable to release AudioRecord", releaseFailure),
                )
            } finally {
                stateLock.withLock {
                    closed = true
                    closing = false
                    started = false
                }
            }

            failure?.let { throw it }
        }
    }

    private fun stopActiveRecordingIfNeeded(): CaptureException? {
        val shouldStop = stateLock.withLock {
            if (closed || !started || stopAttempted) {
                false
            } else {
                stopAttempted = true
                started = false
                true
            }
        }
        if (!shouldStop) return null

        return try {
            audioRecord.stop()
            null
        } catch (failure: Throwable) {
            CaptureException("Unable to stop playback capture", failure)
        }
    }

    private fun waitForInFlightReads(): CaptureException? {
        var interrupted: InterruptedException? = null
        stateLock.withLock {
            while (inFlightReads > 0) {
                try {
                    readsFinished.await()
                } catch (failure: InterruptedException) {
                    if (interrupted == null) {
                        interrupted = failure
                    } else {
                        interrupted.addSuppressed(failure)
                    }
                }
            }
        }
        if (interrupted != null) {
            Thread.currentThread().interrupt()
            return CaptureException("Interrupted while waiting for playback capture read to finish", interrupted)
        }
        return null
    }

    private fun combineFailures(primary: CaptureException?, additional: CaptureException): CaptureException {
        if (primary == null) return additional
        primary.addSuppressed(additional)
        return primary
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
