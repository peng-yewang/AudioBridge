package io.audiobridge.androidapp.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderInputTest {
    @Test
    fun rejectsBlankHostAndOutOfRangePort() {
        assertTrue(SenderInput.parse(" ", "28766").isFailure)
        assertTrue(SenderInput.parse("192.168.1.2", "0").isFailure)
        assertTrue(SenderInput.parse("192.168.1.2", "65536").isFailure)
        assertEquals(
            TransportConfigInput("desktop.local", 28766),
            SenderInput.parse("desktop.local", "28766").getOrThrow(),
        )
    }

    @Test
    fun reportsValidationAndCaptureWiringStatus() {
        val store = SenderStatusStore()

        store.start(" ", "28766")
        assertEquals(SenderStatus.InvalidInput, store.status.value)

        store.start("desktop.local", "28766")
        assertEquals(SenderStatus.CaptureNotActive, store.status.value)

        store.stop()
        assertEquals(SenderStatus.Idle, store.status.value)
    }
}
