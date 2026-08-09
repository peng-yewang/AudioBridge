package io.audiobridge.androidapp.session

import io.audiobridge.androidapp.buffer.PcmFramePool
import io.audiobridge.androidapp.capture.PlaybackCaptureSource
import io.audiobridge.androidapp.network.SenderTransport
import io.audiobridge.androidapp.network.TransportConfig
import kotlinx.coroutines.ExecutorCoroutineDispatcher

data class SenderDependencies(
    val createTransport: (TransportConfig) -> SenderTransport,
    val createCapture: () -> PlaybackCaptureSource,
    val controlDispatcher: ExecutorCoroutineDispatcher,
    val captureDispatcher: ExecutorCoroutineDispatcher,
    val senderDispatcher: ExecutorCoroutineDispatcher,
    val cleanupDispatcher: ExecutorCoroutineDispatcher,
    val framePool: PcmFramePool = PcmFramePool(),
    val workerJoinTimeoutMillis: Long = DEFAULT_WORKER_JOIN_TIMEOUT_MILLIS,
    val readyPollTimeoutMillis: Long = DEFAULT_READY_POLL_TIMEOUT_MILLIS,
) {
    init {
        require(workerJoinTimeoutMillis > 0) { "Worker join timeout must be positive" }
        require(readyPollTimeoutMillis > 0) { "Ready poll timeout must be positive" }
        require(
            controlDispatcher.executor !== captureDispatcher.executor &&
                controlDispatcher.executor !== senderDispatcher.executor &&
                controlDispatcher.executor !== cleanupDispatcher.executor &&
                captureDispatcher.executor !== senderDispatcher.executor &&
                captureDispatcher.executor !== cleanupDispatcher.executor &&
                senderDispatcher.executor !== cleanupDispatcher.executor,
        ) {
            "Control, capture, sender, and cleanup dispatchers must use independent executors"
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
