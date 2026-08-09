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
}
