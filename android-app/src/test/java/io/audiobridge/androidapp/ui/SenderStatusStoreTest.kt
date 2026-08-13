package io.audiobridge.androidapp.ui

import io.audiobridge.androidapp.session.SenderFailureCategory
import io.audiobridge.androidapp.session.SenderMetricsSnapshot
import io.audiobridge.androidapp.session.SenderSnapshot
import io.audiobridge.androidapp.session.SenderState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderStatusStoreTest {
    @Test
    fun publishMakesTheLatestImmutableSnapshotAvailableToCollectors() = runBlocking {
        val store = SenderStatusStore()
        val snapshot = SenderSnapshot(
            state = SenderState.FAILED,
            message = "Desktop rejected the requested audio format",
            failureCategory = SenderFailureCategory.HANDSHAKE_REJECTION,
            metrics = SenderMetricsSnapshot(
                capturedFrames = 4,
                capturedBytes = 15360,
                sentFrames = 3,
                sentBytes = 11520,
                droppedFrames = 1,
                droppedBytes = 3840,
                shortReads = 2,
                queueWatermark = 4,
                transportFailures = 1,
            ),
        )

        store.publish(snapshot)

        assertEquals(snapshot, store.status.value.snapshot)
        assertEquals(snapshot, store.status.first().snapshot)
    }

    @Test
    fun consentAndNoticeUpdatesStayInTheSingleStatusBridge() {
        val store = SenderStatusStore()

        store.beginConsent()
        assertEquals(true, store.status.value.consentPending)
        assertEquals(null, store.status.value.notice)

        store.publishNotice(SenderNotice.AUDIO_PERMISSION_DENIED)
        assertEquals(false, store.status.value.consentPending)
        assertEquals(SenderNotice.AUDIO_PERMISSION_DENIED, store.status.value.notice)
    }

    @Test
    fun failedRetryThenAudioOrProjectionDenialIsPresentedAsCleanIdle() {
        listOf(
            SenderNotice.AUDIO_PERMISSION_DENIED,
            SenderNotice.PROJECTION_PERMISSION_DENIED,
        ).forEach { denial ->
            val store = SenderStatusStore()
            store.publish(failedSnapshot())

            store.beginConsent()
            assertCleanIdle(store.status.value, consentPending = true)

            store.publishNotice(denial)
            val status = store.status.value
            val view = senderScreenState(status)
            assertCleanIdle(status, consentPending = false)
            assertEquals(denial, status.notice)
            assertTrue(view.startEnabled)
            assertFalse(view.stopEnabled)
            assertNull(view.failureCategory)
            assertNull(view.failureText)
        }
    }

    @Test
    fun failedThenInvalidInputClearsOldFailureAndMetrics() {
        val store = SenderStatusStore()
        store.publish(failedSnapshot())

        store.publishNotice(SenderNotice.INVALID_INPUT)

        val status = store.status.value
        val view = senderScreenState(status)
        assertCleanIdle(status, consentPending = false)
        assertEquals(SenderNotice.INVALID_INPUT, status.notice)
        assertTrue(view.startEnabled)
        assertFalse(view.stopEnabled)
        assertNull(view.failureCategory)
        assertNull(view.failureText)
    }

    @Test
    fun activeServiceCommandRejectionPreservesStreamingSnapshotAndMetrics() {
        val metrics = SenderMetricsSnapshot.EMPTY.copy(
            sentFrames = 9,
            sentBytes = 34_560,
            droppedFrames = 2,
            droppedBytes = 7_680,
            queueWatermark = 3,
        )
        val streaming = SenderSnapshot(
            state = SenderState.STREAMING,
            message = null,
            failureCategory = null,
            metrics = metrics,
        )
        val store = SenderStatusStore()
        store.publish(streaming)

        store.publishNotice(SenderNotice.SERVICE_COMMAND_REJECTED)

        val status = store.status.value
        val view = senderScreenState(status)
        assertEquals(streaming, status.snapshot)
        assertEquals(SenderNotice.SERVICE_COMMAND_REJECTED, status.notice)
        assertFalse(view.startEnabled)
        assertTrue(view.stopEnabled)
        assertEquals(9, view.sentFrames)
        assertEquals(2, view.droppedFrames)
        assertEquals(3, view.queueWatermark)
    }

    private fun failedSnapshot(): SenderSnapshot =
        SenderSnapshot(
            state = SenderState.FAILED,
            message = "Previous failure",
            failureCategory = SenderFailureCategory.CONNECTION,
            metrics = SenderMetricsSnapshot.EMPTY.copy(
                capturedFrames = 6,
                capturedBytes = 23_040,
                sentFrames = 4,
                sentBytes = 15_360,
                droppedFrames = 2,
                droppedBytes = 7_680,
                queueWatermark = 3,
            ),
            failureCause = IllegalStateException("previous"),
        )

    private fun assertCleanIdle(status: SenderStatus, consentPending: Boolean) {
        assertEquals(SenderState.IDLE, status.snapshot.state)
        assertNull(status.snapshot.message)
        assertNull(status.snapshot.failureCategory)
        assertNull(status.snapshot.failureCause)
        assertEquals(SenderMetricsSnapshot.EMPTY, status.snapshot.metrics)
        assertEquals(consentPending, status.consentPending)
    }
}
