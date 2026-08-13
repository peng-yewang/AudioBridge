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
        var foregroundStarts = 0
        val handler = ServiceCommandHandler(
            coordinator = coordinator,
            onEnterForeground = { foregroundStarts += 1 },
            onStartAccepted = {},
            onStartFailure = {},
            onRejected = {},
        )
        val stop = ParsedServiceCommand.Valid(ServiceCommand.Stop)

        assertEquals(ServiceCommandHandler.START_NOT_STICKY, handler.handle(stop))
        assertEquals(ServiceCommandHandler.START_NOT_STICKY, handler.handle(stop))

        assertEquals(
            listOf("projection", "scope", "dispatchers", "foreground", "service"),
            cleanup.events,
        )
        assertFalse(coordinator.startClaimed)
        assertEquals(0, foregroundStarts)
    }

    @Test
    fun malformedStartStopsColdServiceExactlyOnceWithoutEnteringForeground() {
        val cleanup = RecordingCleanupActions()
        val coordinator = ServiceSessionCoordinator(cleanup)
        val events = mutableListOf<String>()
        val handler = ServiceCommandHandler(
            coordinator = coordinator,
            onEnterForeground = { events += "enter-foreground" },
            onStartAccepted = { events += "start-session" },
            onStartFailure = { events += "start-failure" },
            onRejected = {
                events += "rejected:$it"
                throw IllegalStateException("notice unavailable")
            },
        )

        assertEquals(
            ServiceCommandHandler.START_NOT_STICKY,
            handler.handle(ParsedServiceCommand.Invalid(ServiceCommandRejection.MISSING_HOST)),
        )

        assertEquals(listOf("rejected:MISSING_HOST"), events)
        assertEquals(
            listOf("projection", "scope", "dispatchers", "foreground", "service"),
            cleanup.events,
        )
        assertTrue(coordinator.terminated)
    }

    @Test
    fun acceptedStartEntersForegroundBeforeStartingSessionAndDuplicateDoesNeitherAgain() {
        val cleanup = RecordingCleanupActions()
        val coordinator = ServiceSessionCoordinator(cleanup)
        val events = mutableListOf<String>()
        val handler = ServiceCommandHandler(
            coordinator = coordinator,
            onEnterForeground = { events += "enter-foreground" },
            onStartAccepted = { events += "start-session:${it.host}" },
            onStartFailure = { events += "start-failure" },
            onRejected = { events += "rejected:$it" },
        )
        val command = ParsedServiceCommand.Valid(
            ServiceCommand.Start("desktop.local", 28_766, ServiceCommandParser.RESULT_OK),
        )

        assertEquals(ServiceCommandHandler.START_NOT_STICKY, handler.handle(command))
        assertEquals(ServiceCommandHandler.START_NOT_STICKY, handler.handle(command))

        assertEquals(
            listOf(
                "enter-foreground",
                "start-session:desktop.local",
                "rejected:DUPLICATE_START",
            ),
            events,
        )
        assertTrue(cleanup.events.isEmpty())
        assertFalse(coordinator.terminated)
    }

    @Test
    fun foregroundFailureSkipsSessionAndStopsServiceExactlyOnce() {
        val failure = SecurityException("foreground denied")
        val reportingFailure = IllegalStateException("failure reporting unavailable")
        val cleanup = RecordingCleanupActions()
        val coordinator = ServiceSessionCoordinator(cleanup)
        val started = mutableListOf<ServiceCommand.Start>()
        val failures = mutableListOf<Throwable>()
        val handler = ServiceCommandHandler(
            coordinator = coordinator,
            onEnterForeground = { throw failure },
            onStartAccepted = started::add,
            onStartFailure = {
                failures += it
                throw reportingFailure
            },
            onRejected = {},
        )
        val command = ParsedServiceCommand.Valid(
            ServiceCommand.Start("desktop.local", 28_766, ServiceCommandParser.RESULT_OK),
        )

        assertEquals(ServiceCommandHandler.START_NOT_STICKY, handler.handle(command))

        assertTrue(started.isEmpty())
        assertEquals(listOf(failure), failures)
        assertEquals(
            listOf("projection", "scope", "dispatchers", "foreground", "service"),
            cleanup.events,
        )
        assertTrue(coordinator.terminated)
    }

    @Test
    fun synchronousSessionStartFailureStillReturnsNotStickyAndStopsService() {
        val failure = IllegalStateException("session setup admission failed")
        val cleanup = RecordingCleanupActions()
        val coordinator = ServiceSessionCoordinator(cleanup)
        val events = mutableListOf<String>()
        val failures = mutableListOf<Throwable>()
        val handler = ServiceCommandHandler(
            coordinator = coordinator,
            onEnterForeground = { events += "enter-foreground" },
            onStartAccepted = { throw failure },
            onStartFailure = failures::add,
            onRejected = {},
        )
        val command = ParsedServiceCommand.Valid(
            ServiceCommand.Start("desktop.local", 28_766, ServiceCommandParser.RESULT_OK),
        )

        assertEquals(ServiceCommandHandler.START_NOT_STICKY, handler.handle(command))

        assertEquals(listOf("enter-foreground"), events)
        assertEquals(listOf(failure), failures)
        assertEquals(
            listOf("projection", "scope", "dispatchers", "foreground", "service"),
            cleanup.events,
        )
        assertTrue(coordinator.terminated)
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
