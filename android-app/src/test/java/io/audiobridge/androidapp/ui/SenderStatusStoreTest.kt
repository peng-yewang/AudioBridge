package io.audiobridge.androidapp.ui

import io.audiobridge.androidapp.session.SenderFailureCategory
import io.audiobridge.androidapp.session.SenderMetricsSnapshot
import io.audiobridge.androidapp.session.SenderSnapshot
import io.audiobridge.androidapp.session.SenderState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
}
