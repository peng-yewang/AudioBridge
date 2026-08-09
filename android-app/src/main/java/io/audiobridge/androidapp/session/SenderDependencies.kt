package io.audiobridge.androidapp.session

import io.audiobridge.androidapp.buffer.PcmFramePool
import io.audiobridge.androidapp.capture.PlaybackCaptureSource
import io.audiobridge.androidapp.network.SenderTransport
import io.audiobridge.androidapp.network.TransportConfig
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

data class SenderDependencies(
    val createTransport: (TransportConfig) -> SenderTransport,
    val createCapture: () -> PlaybackCaptureSource,
    val controlDispatcher: CoroutineDispatcher = Dispatchers.Default,
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    val cleanupDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    val framePool: PcmFramePool = PcmFramePool(),
    val workerJoinTimeoutMillis: Long = DEFAULT_WORKER_JOIN_TIMEOUT_MILLIS,
    val readyPollTimeoutMillis: Long = DEFAULT_READY_POLL_TIMEOUT_MILLIS,
) {
    init {
        require(workerJoinTimeoutMillis > 0) { "Worker join timeout must be positive" }
        require(readyPollTimeoutMillis > 0) { "Ready poll timeout must be positive" }
        require(cleanupDispatcher !== ioDispatcher) {
            "Cleanup dispatcher must be independent from worker IO dispatcher"
        }
    }

    companion object {
        const val DEFAULT_WORKER_JOIN_TIMEOUT_MILLIS = 1_000L
        const val DEFAULT_READY_POLL_TIMEOUT_MILLIS = 10L
    }
}

enum class SenderStopReason {
    USER_REQUEST,
    PROJECTION_REVOKED,
}
