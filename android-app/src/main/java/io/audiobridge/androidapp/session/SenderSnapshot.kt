package io.audiobridge.androidapp.session

data class SenderSnapshot(
    val state: SenderState,
    val message: String?,
    val failureCategory: SenderFailureCategory?,
    val metrics: SenderMetricsSnapshot,
    val failureCause: Throwable? = null,
) {
    companion object {
        fun idle(): SenderSnapshot =
            SenderSnapshot(
                state = SenderState.IDLE,
                message = null,
                failureCategory = null,
                metrics = SenderMetricsSnapshot.EMPTY,
            )
    }
}
