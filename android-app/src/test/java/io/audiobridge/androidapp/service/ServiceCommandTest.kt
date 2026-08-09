package io.audiobridge.androidapp.service

import io.audiobridge.androidapp.session.SenderStopReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceCommandTest {
    @Test
    fun validStartNormalizesHostAndKeepsOneTimeConsentFields() {
        val parsed = ServiceCommandParser.parse(
            action = ServiceCommandParser.ACTION_START,
            host = "  desktop.local  ",
            port = 28_766,
            resultCode = ServiceCommandParser.RESULT_OK,
            hasProjectionData = true,
        )

        assertEquals(
            ParsedServiceCommand.Valid(
                ServiceCommand.Start(
                    host = "desktop.local",
                    port = 28_766,
                    resultCode = ServiceCommandParser.RESULT_OK,
                ),
            ),
            parsed,
        )
    }

    @Test
    fun startRejectsEveryMissingOrInvalidRequiredField() {
        val cases = listOf(
            fields(host = null) to ServiceCommandRejection.MISSING_HOST,
            fields(host = "  ") to ServiceCommandRejection.INVALID_HOST,
            fields(port = null) to ServiceCommandRejection.MISSING_PORT,
            fields(port = 0) to ServiceCommandRejection.INVALID_PORT,
            fields(port = 65_536) to ServiceCommandRejection.INVALID_PORT,
            fields(resultCode = null) to ServiceCommandRejection.MISSING_RESULT_CODE,
            fields(resultCode = 0) to ServiceCommandRejection.INVALID_RESULT_CODE,
            fields(hasProjectionData = false) to ServiceCommandRejection.MISSING_PROJECTION_DATA,
        )

        cases.forEach { (fields, expected) ->
            assertEquals(
                "fields=$fields",
                ParsedServiceCommand.Invalid(expected),
                ServiceCommandParser.parse(
                    action = ServiceCommandParser.ACTION_START,
                    host = fields.host,
                    port = fields.port,
                    resultCode = fields.resultCode,
                    hasProjectionData = fields.hasProjectionData,
                ),
            )
        }
    }

    @Test
    fun stopIsValidWithoutStartExtras() {
        assertEquals(
            ParsedServiceCommand.Valid(ServiceCommand.Stop),
            ServiceCommandParser.parse(
                action = ServiceCommandParser.ACTION_STOP,
                host = null,
                port = null,
                resultCode = null,
                hasProjectionData = false,
            ),
        )
    }

    @Test
    fun commandHandlerRejectsDuplicateStartAndAlwaysReturnsNotSticky() {
        val cleanup = RecordingCleanupActions()
        val coordinator = ServiceSessionCoordinator(cleanup)
        val accepted = mutableListOf<ServiceCommand.Start>()
        val rejected = mutableListOf<ServiceCommandRejection>()
        val handler = ServiceCommandHandler(coordinator, accepted::add, rejected::add)
        val command = ParsedServiceCommand.Valid(
            ServiceCommand.Start("desktop.local", 28_766, ServiceCommandParser.RESULT_OK),
        )

        assertEquals(ServiceCommandHandler.START_NOT_STICKY, handler.handle(command))
        assertEquals(ServiceCommandHandler.START_NOT_STICKY, handler.handle(command))

        assertEquals(1, accepted.size)
        assertEquals(listOf(ServiceCommandRejection.DUPLICATE_START), rejected)
        assertTrue(coordinator.startClaimed)
        assertTrue(cleanup.events.isEmpty())
    }

    @Test
    fun stopWithoutAnActiveSessionIsIdempotentAndCleansForegroundServiceOnce() {
        val cleanup = RecordingCleanupActions()
        val coordinator = ServiceSessionCoordinator(cleanup)
        val handler = ServiceCommandHandler(coordinator, {}, {})
        val stop = ParsedServiceCommand.Valid(ServiceCommand.Stop)

        assertEquals(ServiceCommandHandler.START_NOT_STICKY, handler.handle(stop))
        assertEquals(ServiceCommandHandler.START_NOT_STICKY, handler.handle(stop))

        assertEquals(
            listOf("projection", "scope", "dispatchers", "foreground", "service"),
            cleanup.events,
        )
        assertFalse(coordinator.startClaimed)
    }

    private fun fields(
        host: String? = "desktop.local",
        port: Int? = 28_766,
        resultCode: Int? = ServiceCommandParser.RESULT_OK,
        hasProjectionData: Boolean = true,
    ) = StartFields(host, port, resultCode, hasProjectionData)

    private data class StartFields(
        val host: String?,
        val port: Int?,
        val resultCode: Int?,
        val hasProjectionData: Boolean,
    )
}

internal class RecordingCleanupActions : ServiceSessionCleanupActions {
    val events = mutableListOf<String>()
    val failures = mutableListOf<Throwable>()

    override fun stopProjection() {
        events += "projection"
    }

    override fun cancelServiceScope() {
        events += "scope"
    }

    override fun closeDispatchers() {
        events += "dispatchers"
    }

    override fun stopForeground() {
        events += "foreground"
    }

    override fun stopService() {
        events += "service"
    }

    override fun reportCleanupFailure(failure: Throwable) {
        failures += failure
    }
}
