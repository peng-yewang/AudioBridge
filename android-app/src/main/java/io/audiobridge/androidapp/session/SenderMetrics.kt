package io.audiobridge.androidapp.session

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class SenderMetrics {
    private val capturedFrames = AtomicLong()
    private val capturedBytes = AtomicLong()
    private val sentFrames = AtomicLong()
    private val sentBytes = AtomicLong()
    private val droppedFrames = AtomicLong()
    private val droppedBytes = AtomicLong()
    private val shortReads = AtomicLong()
    private val queueWatermark = AtomicInteger()
    private val transportFailures = AtomicLong()

    fun recordCaptured(byteCount: Int) = recordFrame(capturedFrames, capturedBytes, byteCount)

    fun recordSent(byteCount: Int) = recordFrame(sentFrames, sentBytes, byteCount)

    fun recordDropped(byteCount: Int) = recordFrame(droppedFrames, droppedBytes, byteCount)

    fun recordShortRead() {
        shortReads.incrementAndGet()
    }

    fun observeQueueWatermark(size: Int) {
        require(size >= 0) { "Queue watermark must not be negative" }
        queueWatermark.accumulateAndGet(size, ::maxOf)
    }

    fun recordTransportFailure() {
        transportFailures.incrementAndGet()
    }

    fun snapshot(): SenderMetricsSnapshot =
        SenderMetricsSnapshot(
            capturedFrames = capturedFrames.get(),
            capturedBytes = capturedBytes.get(),
            sentFrames = sentFrames.get(),
            sentBytes = sentBytes.get(),
            droppedFrames = droppedFrames.get(),
            droppedBytes = droppedBytes.get(),
            shortReads = shortReads.get(),
            queueWatermark = queueWatermark.get(),
            transportFailures = transportFailures.get(),
        )

    internal fun reset() {
        capturedFrames.set(0)
        capturedBytes.set(0)
        sentFrames.set(0)
        sentBytes.set(0)
        droppedFrames.set(0)
        droppedBytes.set(0)
        shortReads.set(0)
        queueWatermark.set(0)
        transportFailures.set(0)
    }

    private fun recordFrame(frames: AtomicLong, bytes: AtomicLong, byteCount: Int) {
        require(byteCount >= 0) { "Byte count must not be negative" }
        frames.incrementAndGet()
        bytes.addAndGet(byteCount.toLong())
    }
}

data class SenderMetricsSnapshot(
    val capturedFrames: Long,
    val capturedBytes: Long,
    val sentFrames: Long,
    val sentBytes: Long,
    val droppedFrames: Long,
    val droppedBytes: Long,
    val shortReads: Long,
    val queueWatermark: Int,
    val transportFailures: Long,
) {
    companion object {
        val EMPTY = SenderMetricsSnapshot(
            capturedFrames = 0,
            capturedBytes = 0,
            sentFrames = 0,
            sentBytes = 0,
            droppedFrames = 0,
            droppedBytes = 0,
            shortReads = 0,
            queueWatermark = 0,
            transportFailures = 0,
        )
    }
}
