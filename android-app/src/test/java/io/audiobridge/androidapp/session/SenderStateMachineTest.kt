package io.audiobridge.androidapp.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderStateMachineTest {
    @Test
    fun happyPathRequiresHandshakeBeforeStreaming() {
        val machine = SenderStateMachine()

        assertEquals(SenderState.STARTING, machine.on(SenderEvent.StartRequested).state)
        assertEquals(SenderState.CONNECTING, machine.on(SenderEvent.ServiceStarted).state)
        assertEquals(SenderState.NEGOTIATING, machine.on(SenderEvent.TcpConnected).state)
        assertEquals(SenderState.STREAMING, machine.on(SenderEvent.HandshakeAccepted).state)
        assertEquals(SenderState.STOPPING, machine.on(SenderEvent.StopRequested).state)
        assertEquals(SenderState.STOPPED, machine.on(SenderEvent.CleanupCompleted).state)
    }

    @Test
    fun transitionTableRejectsEveryUnlistedEventStatePair() {
        val states = SenderState.entries
        val events = listOf(
            SenderEvent.StartRequested,
            SenderEvent.ServiceStarted,
            SenderEvent.TcpConnected,
            SenderEvent.HandshakeAccepted,
            SenderEvent.StopRequested,
            SenderEvent.ProjectionRevoked,
            SenderEvent.CleanupCompleted,
            SenderEvent.TerminalFailure(
                SenderFailureCategory.CONNECTION,
                "connection lost",
                IllegalStateException("socket closed"),
            ),
        )

        for (state in states) {
            for (event in events) {
                if (isListedTransition(state, event)) continue

                val machine = machineIn(state)
                try {
                    machine.on(event)
                } catch (error: IllegalStateException) {
                    assertTrue(error.message.orEmpty().contains(state.name))
                    assertTrue(error.message.orEmpty().contains(event::class.simpleName.orEmpty()))
                    continue
                }
                throw AssertionError("Expected $state + $event to be rejected")
            }
        }
    }

    @Test
    fun projectionRevocationStopsNormally() {
        val machine = machineIn(SenderState.STREAMING)

        assertEquals(SenderState.STOPPING, machine.on(SenderEvent.ProjectionRevoked).state)
        assertEquals(SenderState.STOPPED, machine.on(SenderEvent.CleanupCompleted).state)
    }

    @Test
    fun terminalFailureRetainsTheFirstFailure() {
        val machine = machineIn(SenderState.NEGOTIATING)
        val firstCause = IllegalArgumentException("first cause")

        val first = machine.on(
            SenderEvent.TerminalFailure(
                SenderFailureCategory.HANDSHAKE_REJECTION,
                "Desktop rejected the requested audio format",
                firstCause,
            ),
        )
        val later = machine.on(
            SenderEvent.TerminalFailure(
                SenderFailureCategory.PROTOCOL,
                "later failure",
                IllegalStateException("later cause"),
            ),
        )

        assertEquals(SenderState.FAILED, first.state)
        assertEquals(SenderFailureCategory.HANDSHAKE_REJECTION, later.failureCategory)
        assertEquals("Desktop rejected the requested audio format", later.message)
        assertSame(firstCause, later.failureCause)
    }

    @Test
    fun everyTerminalFailureCategoryProducesFailedSnapshot() {
        for (category in SenderFailureCategory.entries) {
            val snapshot = machineIn(SenderState.STARTING).on(
                SenderEvent.TerminalFailure(category, "failure: $category", null),
            )

            assertEquals(SenderState.FAILED, snapshot.state)
            assertEquals(category, snapshot.failureCategory)
            assertEquals("failure: $category", snapshot.message)
        }
    }

    @Test
    fun stopAndCleanupRepeatsAreIdempotent() {
        val stopping = machineIn(SenderState.STREAMING)
        stopping.on(SenderEvent.StopRequested)
        assertEquals(SenderState.STOPPING, stopping.on(SenderEvent.StopRequested).state)
        assertEquals(SenderState.STOPPING, stopping.on(SenderEvent.ProjectionRevoked).state)
        assertEquals(SenderState.STOPPED, stopping.on(SenderEvent.CleanupCompleted).state)
        assertEquals(SenderState.STOPPED, stopping.on(SenderEvent.CleanupCompleted).state)

        val failed = machineIn(SenderState.CONNECTING)
        failed.on(SenderEvent.TerminalFailure(SenderFailureCategory.CONNECTION, "offline", null))
        assertEquals(SenderState.FAILED, failed.on(SenderEvent.StopRequested).state)
        assertEquals(SenderState.FAILED, failed.on(SenderEvent.CleanupCompleted).state)
    }

    @Test
    fun acceptedStartFromTerminalStateClearsFailureAndResetsMetrics() {
        val machine = machineIn(SenderState.STARTING)
        machine.metrics.recordCaptured(3840)
        machine.on(SenderEvent.TerminalFailure(SenderFailureCategory.CONNECTION, "offline", null))

        val restart = machine.on(SenderEvent.StartRequested)

        assertEquals(SenderState.STARTING, restart.state)
        assertEquals(null, restart.message)
        assertEquals(null, restart.failureCategory)
        assertEquals(0L, restart.metrics.capturedFrames)
        assertEquals(0L, restart.metrics.capturedBytes)
    }

    @Test
    fun metricsSnapshotsDoNotChangeAfterLaterCounterUpdates() {
        val metrics = SenderMetrics()
        metrics.recordCaptured(3840)
        metrics.recordSent(3840)
        metrics.recordDropped(3840)
        metrics.recordShortRead()
        metrics.observeQueueWatermark(3)
        metrics.recordTransportFailure()

        val first = metrics.snapshot()
        metrics.recordCaptured(3840)
        metrics.observeQueueWatermark(1)

        assertEquals(1L, first.capturedFrames)
        assertEquals(3840L, first.capturedBytes)
        assertEquals(1L, first.sentFrames)
        assertEquals(3840L, first.sentBytes)
        assertEquals(1L, first.droppedFrames)
        assertEquals(3840L, first.droppedBytes)
        assertEquals(1L, first.shortReads)
        assertEquals(3, first.queueWatermark)
        assertEquals(1L, first.transportFailures)
        assertEquals(2L, metrics.snapshot().capturedFrames)
        assertEquals(3, metrics.snapshot().queueWatermark)
    }

    private fun isListedTransition(state: SenderState, event: SenderEvent): Boolean =
        when (event) {
            SenderEvent.StartRequested -> state in setOf(SenderState.IDLE, SenderState.STOPPED, SenderState.FAILED)
            SenderEvent.ServiceStarted -> state == SenderState.STARTING
            SenderEvent.TcpConnected -> state == SenderState.CONNECTING
            SenderEvent.HandshakeAccepted -> state == SenderState.NEGOTIATING
            SenderEvent.StopRequested -> state in setOf(
                SenderState.STARTING,
                SenderState.CONNECTING,
                SenderState.NEGOTIATING,
                SenderState.STREAMING,
                SenderState.STOPPING,
                SenderState.FAILED,
            )
            SenderEvent.ProjectionRevoked -> state in setOf(
                SenderState.STARTING,
                SenderState.CONNECTING,
                SenderState.NEGOTIATING,
                SenderState.STREAMING,
                SenderState.STOPPING,
            )
            SenderEvent.CleanupCompleted -> state in setOf(SenderState.STOPPING, SenderState.STOPPED, SenderState.FAILED)
            is SenderEvent.TerminalFailure -> state in setOf(
                SenderState.STARTING,
                SenderState.CONNECTING,
                SenderState.NEGOTIATING,
                SenderState.STREAMING,
                SenderState.STOPPING,
                SenderState.FAILED,
            )
        }

    private fun machineIn(state: SenderState): SenderStateMachine {
        val machine = SenderStateMachine()
        if (state == SenderState.IDLE) return machine

        machine.on(SenderEvent.StartRequested)
        if (state == SenderState.STARTING) return machine

        machine.on(SenderEvent.ServiceStarted)
        if (state == SenderState.CONNECTING) return machine

        machine.on(SenderEvent.TcpConnected)
        if (state == SenderState.NEGOTIATING) return machine

        machine.on(SenderEvent.HandshakeAccepted)
        if (state == SenderState.STREAMING) return machine

        if (state == SenderState.STOPPING) {
            machine.on(SenderEvent.StopRequested)
            return machine
        }

        if (state == SenderState.STOPPED) {
            machine.on(SenderEvent.StopRequested)
            machine.on(SenderEvent.CleanupCompleted)
            return machine
        }

        machine.on(SenderEvent.TerminalFailure(SenderFailureCategory.CONNECTION, "offline", null))
        return machine
    }
}
