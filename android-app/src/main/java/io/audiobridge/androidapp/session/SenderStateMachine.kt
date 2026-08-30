package io.audiobridge.androidapp.session

class SenderStateMachine {
    private var state = SenderState.IDLE
    private var message: String? = null
    private var failureCategory: SenderFailureCategory? = null
    private var failureCause: Throwable? = null

    val metrics = SenderMetrics()

    val snapshot: SenderSnapshot
        @Synchronized get() = currentSnapshot()

    @Synchronized
    fun on(event: SenderEvent): SenderSnapshot {
        when (event) {
            SenderEvent.StartRequested -> start()
            SenderEvent.ServiceStarted -> transition(SenderState.STARTING, SenderState.CONNECTING, event)
            SenderEvent.TcpConnected -> transition(SenderState.CONNECTING, SenderState.NEGOTIATING, event)
            SenderEvent.HandshakeAccepted -> transition(SenderState.NEGOTIATING, SenderState.STREAMING, event)
            SenderEvent.StopRequested -> stop(event, allowFailed = true)
            SenderEvent.ProjectionRevoked -> stop(event, allowFailed = false)
            SenderEvent.CleanupCompleted -> cleanup(event)
            is SenderEvent.TerminalFailure -> fail(event)
        }
        return currentSnapshot()
    }

    private fun start() {
        if (state !in setOf(SenderState.IDLE, SenderState.STOPPED, SenderState.FAILED)) {
            invalid(SenderEvent.StartRequested)
        }
        state = SenderState.STARTING
        message = null
        failureCategory = null
        failureCause = null
        metrics.reset()
    }

    private fun transition(expected: SenderState, next: SenderState, event: SenderEvent) {
        if (state != expected) invalid(event)
        state = next
    }

    private fun stop(event: SenderEvent, allowFailed: Boolean) {
        when (state) {
            SenderState.STARTING,
            SenderState.CONNECTING,
            SenderState.NEGOTIATING,
            SenderState.STREAMING,
                -> state = SenderState.STOPPING
            SenderState.STOPPING -> Unit
            SenderState.FAILED -> if (!allowFailed) invalid(event)
            else -> invalid(event)
        }
    }

    private fun cleanup(event: SenderEvent) {
        when (state) {
            SenderState.STOPPING -> state = SenderState.STOPPED
            SenderState.STOPPED,
            SenderState.FAILED,
                -> Unit
            else -> invalid(event)
        }
    }

    private fun fail(event: SenderEvent.TerminalFailure) {
        when (state) {
            SenderState.STARTING,
            SenderState.CONNECTING,
            SenderState.NEGOTIATING,
            SenderState.STREAMING,
            SenderState.STOPPING,
                -> {
                    state = SenderState.FAILED
                    message = event.message
                    failureCategory = event.category
                    failureCause = event.cause
                }
            SenderState.FAILED -> Unit
            else -> invalid(event)
        }
    }

    private fun currentSnapshot(): SenderSnapshot =
        SenderSnapshot(
            state = state,
            message = message,
            failureCategory = failureCategory,
            metrics = metrics.snapshot(),
            failureCause = failureCause,
        )

    private fun invalid(event: SenderEvent): Nothing =
        throw IllegalStateException("Invalid sender transition: state=$state, event=$event")
}
