package io.audiobridge.androidapp.buffer

data class PcmFramePoolMetrics(
    val capacitySlots: Int,
    val freeSlots: Int,
    val readySlots: Int,
    val publishedFrames: Long,
    val deliveredFrames: Long,
    val overflowDroppedFrames: Long,
    val contentionDroppedFrames: Long,
    val readyHighWatermark: Int,
)
