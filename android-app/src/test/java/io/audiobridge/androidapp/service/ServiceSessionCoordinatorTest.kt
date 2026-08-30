package io.audiobridge.androidapp.service

import io.audiobridge.androidapp.session.SenderStopReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceSessionCoordinatorTest {
    @Test
    fun projectionRevocationRequestsControllerStopAndWaitsForTerminationBeforeCleanup() {
        val cleanup = RecordingCleanupActions()
        val coordinator = ServiceSessionCoordinator(cleanup)
        val stopReasons = mutableListOf<SenderStopReason>()

        assertTrue(coordinator.claimStart())
        coordinator.attachController(stopReasons::add)
        coordinator.requestStop(SenderStopReason.PROJECTION_REVOKED)

        assertEquals(listOf(SenderStopReason.PROJECTION_REVOKED), stopReasons)
        assertTrue(cleanup.events.isEmpty())

        coordinator.controllerTerminated()

        assertEquals(
            listOf("projection", "scope", "dispatchers", "foreground", "service"),
            cleanup.events,
        )
    }

    @Test
    fun stopThatArrivesDuringSetupIsDeliveredWhenControllerAttaches() {
        val coordinator = ServiceSessionCoordinator(RecordingCleanupActions())
        val stopReasons = mutableListOf<SenderStopReason>()

        assertTrue(coordinator.claimStart())
        coordinator.requestStop(SenderStopReason.USER_REQUEST)
        assertTrue(stopReasons.isEmpty())

        coordinator.attachController(stopReasons::add)

        assertEquals(listOf(SenderStopReason.USER_REQUEST), stopReasons)
    }

    @Test
    fun allTerminationEntrypointsConvergeOnExactOnceControllerStopAndCleanup() {
        val cleanup = RecordingCleanupActions()
        val coordinator = ServiceSessionCoordinator(cleanup)
        val stopReasons = mutableListOf<SenderStopReason>()

        assertTrue(coordinator.claimStart())
        coordinator.attachController(stopReasons::add)
        coordinator.requestStop(SenderStopReason.USER_REQUEST)
        coordinator.requestStop(SenderStopReason.PROJECTION_REVOKED)
        coordinator.requestStop(SenderStopReason.USER_REQUEST)
        coordinator.controllerTerminated()
        coordinator.controllerTerminated()
        coordinator.completeWithoutController()

        assertEquals(listOf(SenderStopReason.USER_REQUEST), stopReasons)
        assertEquals(
            listOf("projection", "scope", "dispatchers", "foreground", "service"),
            cleanup.events,
        )
    }

    @Test
    fun controllerTerminationWithoutAStopRequestStillFinalizesOwnedResources() {
        val cleanup = RecordingCleanupActions()
        val coordinator = ServiceSessionCoordinator(cleanup)

        assertTrue(coordinator.claimStart())
        coordinator.attachController { error("stop should not be requested") }
        coordinator.controllerTerminated()

        assertTrue(coordinator.terminated)
        assertEquals(
            listOf("projection", "scope", "dispatchers", "foreground", "service"),
            cleanup.events,
        )
    }

    @Test
    fun cleanupContinuesAfterFailuresAndReportsEachFailure() {
        val first = IllegalStateException("projection stop failed")
        val second = IllegalStateException("dispatcher close failed")
        val cleanup = object : ServiceSessionCleanupActions {
            val events = mutableListOf<String>()
            val failures = mutableListOf<Throwable>()

            override fun stopProjection() {
                events += "projection"
                throw first
            }

            override fun cancelServiceScope() {
                events += "scope"
            }

            override fun closeDispatchers() {
                events += "dispatchers"
                throw second
            }

            override fun stopForeground() {
                events += "foreground"
                throw IllegalStateException("foreground removal failed")
            }

            override fun stopService() {
                events += "service"
            }

            override fun reportCleanupFailure(failure: Throwable) {
                failures += failure
            }
        }
        val coordinator = ServiceSessionCoordinator(cleanup)

        coordinator.completeWithoutController()

        assertEquals(
            listOf("projection", "scope", "dispatchers", "foreground", "service"),
            cleanup.events,
        )
        assertEquals(3, cleanup.failures.size)
        assertEquals(first, cleanup.failures[0])
        assertEquals(second, cleanup.failures[1])
        assertTrue(coordinator.terminated)
        assertFalse(coordinator.startClaimed)
    }
}
