package io.audiobridge.androidapp.ui

import io.audiobridge.androidapp.session.SenderFailureCategory
import io.audiobridge.androidapp.session.SenderMetricsSnapshot
import io.audiobridge.androidapp.session.SenderSnapshot
import io.audiobridge.androidapp.session.SenderState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderScreenStateTest {
    @Test
    fun inputErrorAndPermissionDenialMapToNonfatalIdleMessages() {
        val invalid = senderScreenState(SenderStatus(notice = SenderNotice.INVALID_INPUT))
        val denied = senderScreenState(SenderStatus(notice = SenderNotice.PROJECTION_PERMISSION_DENIED))

        assertEquals(SenderMessage.INVALID_INPUT, invalid.message)
        assertTrue(invalid.startEnabled)
        assertFalse(invalid.stopEnabled)
        assertNull(invalid.failureText)

        assertEquals(SenderMessage.PROJECTION_PERMISSION_DENIED, denied.message)
        assertTrue(denied.startEnabled)
        assertFalse(denied.stopEnabled)
        assertNull(denied.failureText)
    }

    @Test
    fun consentAndConnectingDisableStartAndExposeActiveProgress() {
        val consent = senderScreenState(SenderStatus(consentPending = true))
        val connecting = senderScreenState(SenderStatus(snapshot = snapshot(SenderState.CONNECTING)))

        assertEquals(SenderMessage.REQUESTING_CAPTURE_PERMISSION, consent.message)
        assertFalse(consent.startEnabled)
        assertFalse(consent.stopEnabled)

        assertEquals(SenderMessage.CONNECTING, connecting.message)
        assertFalse(connecting.startEnabled)
        assertTrue(connecting.stopEnabled)
    }

    @Test
    fun streamingMapsSentDroppedAndQueueMetrics() {
        val metrics = SenderMetricsSnapshot(
            capturedFrames = 15,
            capturedBytes = 57_600,
            sentFrames = 12,
            sentBytes = 46_080,
            droppedFrames = 3,
            droppedBytes = 11_520,
            shortReads = 2,
            queueWatermark = 5,
            transportFailures = 0,
        )

        val state = senderScreenState(
            SenderStatus(snapshot = snapshot(SenderState.STREAMING, metrics = metrics)),
        )

        assertEquals(SenderMessage.STREAMING, state.message)
        assertEquals(12, state.sentFrames)
        assertEquals(3, state.droppedFrames)
        assertEquals(5, state.queueWatermark)
        assertFalse(state.startEnabled)
        assertTrue(state.stopEnabled)
    }

    @Test
    fun terminalSnapshotsDisableStopEnableStartAndRenderFailureText() {
        val stopped = senderScreenState(SenderStatus(snapshot = snapshot(SenderState.STOPPED)))
        val failed = senderScreenState(
            SenderStatus(
                snapshot = snapshot(
                    state = SenderState.FAILED,
                    message = "Desktop rejected the requested audio format",
                    failureCategory = SenderFailureCategory.HANDSHAKE_REJECTION,
                ),
            ),
        )

        assertTrue(stopped.startEnabled)
        assertFalse(stopped.stopEnabled)
        assertEquals(SenderMessage.STOPPED, stopped.message)

        assertTrue(failed.startEnabled)
        assertFalse(failed.stopEnabled)
        assertEquals(SenderMessage.FAILED, failed.message)
        assertEquals("Desktop rejected the requested audio format", failed.failureText)
        assertEquals(SenderFailureCategory.HANDSHAKE_REJECTION, failed.failureCategory)
    }

    private fun snapshot(
        state: SenderState,
        message: String? = null,
        failureCategory: SenderFailureCategory? = null,
        metrics: SenderMetricsSnapshot = SenderMetricsSnapshot.EMPTY,
    ) = SenderSnapshot(
        state = state,
        message = message,
        failureCategory = failureCategory,
        metrics = metrics,
    )
}
