package io.audiobridge.androidapp.service

import io.audiobridge.androidapp.session.SenderStopReason
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

interface ServiceSessionCleanupActions {
    fun stopProjection()

    fun cancelServiceScope()

    fun closeDispatchers()

    fun stopForeground()

    fun stopService()

    fun reportCleanupFailure(failure: Throwable)
}

class ServiceSessionCoordinator(
    private val cleanupActions: ServiceSessionCleanupActions,
) {
    private val startClaim = AtomicBoolean()
    private val terminal = AtomicBoolean()
    private val finalized = AtomicBoolean()
    private val requestedStop = AtomicReference<SenderStopReason?>()
    private val controllerStop = AtomicReference<((SenderStopReason) -> Unit)?>(null)
    private val controllerStopDispatched = AtomicBoolean()
    private val lifecycleLock = Any()

    val startClaimed: Boolean
        get() = startClaim.get()

    val stopRequested: Boolean
        get() = requestedStop.get() != null

    val terminated: Boolean
        get() = terminal.get()

    fun claimStart(): Boolean = synchronized(lifecycleLock) {
        if (terminal.get()) return@synchronized false
        startClaim.compareAndSet(false, true)
    }

    fun attachController(requestStop: (SenderStopReason) -> Unit): Boolean {
        val attached = synchronized(lifecycleLock) {
            if (!startClaim.get() || terminal.get()) return@synchronized false
            check(controllerStop.compareAndSet(null, requestStop)) {
                "A sender controller is already attached"
            }
            true
        }
        if (!attached) return false
        dispatchStopIfReady()
        return !terminal.get()
    }

    fun requestStop(reason: SenderStopReason) {
        if (terminal.get()) return
        requestedStop.compareAndSet(null, reason)
        dispatchStopIfReady()
    }

    fun controllerTerminated() {
        val shouldFinalize = synchronized(lifecycleLock) {
            terminal.compareAndSet(false, true)
        }
        if (shouldFinalize) finalizeResources()
    }

    fun completeWithoutController() {
        val shouldFinalize = synchronized(lifecycleLock) {
            if (controllerStop.get() != null) return@synchronized false
            terminal.compareAndSet(false, true)
        }
        if (shouldFinalize) finalizeResources()
    }

    private fun dispatchStopIfReady() {
        if (terminal.get()) return
        val reason = requestedStop.get() ?: return
        val stop = controllerStop.get() ?: return
        if (!controllerStopDispatched.compareAndSet(false, true)) return
        try {
            stop(reason)
        } catch (failure: Throwable) {
            reportFailure(failure)
        }
    }

    private fun finalizeResources() {
        if (!finalized.compareAndSet(false, true)) return
        cleanupStep(cleanupActions::stopProjection)
        cleanupStep(cleanupActions::cancelServiceScope)
        cleanupStep(cleanupActions::closeDispatchers)
        cleanupStep(cleanupActions::stopForeground)
        cleanupStep(cleanupActions::stopService)
    }

    private fun cleanupStep(operation: () -> Unit) {
        try {
            operation()
        } catch (failure: Throwable) {
            reportFailure(failure)
        }
    }

    private fun reportFailure(failure: Throwable) {
        try {
            cleanupActions.reportCleanupFailure(failure)
        } catch (_: Throwable) {
            // Cleanup must continue even if failure reporting itself is unavailable.
        }
    }
}
