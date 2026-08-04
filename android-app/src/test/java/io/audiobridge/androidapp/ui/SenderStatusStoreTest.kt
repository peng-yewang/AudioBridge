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

        assertEquals(snapshot, store.snapshot.value)
        assertEquals(snapshot, store.snapshot.first())
    }

    @Test
    fun legacyInputStatusRemainsCompatibleWithTheExistingScreen() {
        val store = SenderStatusStore()

        store.start(" ", "28766")
        assertEquals(SenderStatus.InvalidInput, store.status.value)

        store.start("desktop.local", "28766")
        assertEquals(SenderStatus.CaptureNotActive, store.status.value)

        store.stop()
        assertEquals(SenderStatus.Idle, store.status.value)
    }
}
