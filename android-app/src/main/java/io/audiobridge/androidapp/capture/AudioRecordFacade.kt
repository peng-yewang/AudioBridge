package io.audiobridge.androidapp.capture

import android.Manifest
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import androidx.annotation.RequiresPermission

/** Android-free seam used by [AndroidPlaybackCaptureSource] and its local JVM tests. */
interface AudioRecordFacade {
    val initialized: Boolean

    fun startRecording()

    fun readBlocking(destination: ByteArray, offset: Int, length: Int): Int

    fun stop()

    fun release()
}

internal class FrameworkAudioRecordFacade private constructor(
    private val audioRecord: AudioRecord,
) : AudioRecordFacade {
    override val initialized: Boolean
        get() = audioRecord.state == AudioRecord.STATE_INITIALIZED

    override fun startRecording() {
        audioRecord.startRecording()
    }

    override fun readBlocking(destination: ByteArray, offset: Int, length: Int): Int =
        audioRecord.read(destination, offset, length, AudioRecord.READ_BLOCKING)

    override fun stop() {
        audioRecord.stop()
    }

    override fun release() {
        audioRecord.release()
    }

    companion object {
        @RequiresPermission(Manifest.permission.RECORD_AUDIO)
        fun create(mediaProjection: MediaProjection): AudioRecordFacade {
            val minBufferSize = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBufferSize <= 0) {
                throw CaptureException("AudioRecord minimum buffer size failed: $minBufferSize")
            }

            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val audioFormat = AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE_HZ)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()
            val audioRecord = AudioRecord.Builder()
                .setAudioFormat(audioFormat)
                .setAudioPlaybackCaptureConfig(captureConfig)
                .setBufferSizeInBytes(selectBufferSize(minBufferSize))
                .build()
            return FrameworkAudioRecordFacade(audioRecord)
        }

        private fun selectBufferSize(minBufferSize: Int): Int {
            val requestedSize = maxOf(minBufferSize, MIN_CAPTURE_BUFFER_BYTES)
            val remainder = requestedSize % PCM_FRAME_BYTES
            return if (remainder == 0) requestedSize else requestedSize + PCM_FRAME_BYTES - remainder
        }

        private const val SAMPLE_RATE_HZ = 48_000
        private const val PCM_FRAME_BYTES = 4
        private const val FRAME_CHUNK_BYTES = 3_840
        private const val MIN_CAPTURE_BUFFER_BYTES = 4 * FRAME_CHUNK_BYTES
    }
}
