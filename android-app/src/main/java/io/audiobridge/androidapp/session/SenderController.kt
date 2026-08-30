package io.audiobridge.androidapp.session

import io.audiobridge.androidapp.buffer.PcmFrameSlot
import io.audiobridge.androidapp.capture.CaptureException
import io.audiobridge.androidapp.capture.PlaybackCaptureSource
import io.audiobridge.androidapp.network.SenderTransport
import io.audiobridge.androidapp.network.TransportConfig
import io.audiobridge.androidapp.network.TransportException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class SenderController private constructor(
    private val dependencies: SenderDependencies,
    private val beforeLifecycleStart: () -> Unit,
) {
    constructor(dependencies: SenderDependencies) : this(dependencies, {})

    private val stateMachine = SenderStateMachine()
    private val controlDispatcher = dependencies.controlDispatcher.limitedParallelism(1)
    private val scope = CoroutineScope(
        SupervisorJob() + controlDispatcher + CoroutineName(CONTROLLER_NAME),
    )
    private val mutableSnapshots = MutableStateFlow(SenderSnapshot.idle())
    private val started = AtomicBoolean()
    private val terminalDecision = AtomicReference<TerminalDecision?>()
    private val cleanupScheduled = AtomicBoolean()
    private val finalizationStarted = AtomicBoolean()
    private val resourcesLock = Any()
    private val termination = CompletableDeferred<SenderSnapshot>()

    @Volatile
    private var transport: SenderTransport? = null

    @Volatile
    private var capture: PlaybackCaptureSource? = null

    @Volatile
    private var lifecycleWorker: Job? = null

    @Volatile
    private var captureWorker: Job? = null

    @Volatile
    private var senderWorker: Job? = null

    @Volatile
    private var metricsPublisherWorker: Job? = null

    private var cleanupStarted = false
    private var lifecyclePhase = LifecyclePhase.OTHER
    private var transportClosed = false
    private var captureStopped = false
    private var captureClosed = false

    val snapshots: StateFlow<SenderSnapshot> = mutableSnapshots.asStateFlow()

    val snapshot: SenderSnapshot
        get() = snapshots.value

    fun start(config: TransportConfig) {
        val worker = synchronized(resourcesLock) {
            check(!started.get()) { "SenderController can only be started once" }
            publish(SenderEvent.StartRequested)
            scope.launch(CoroutineName(LIFECYCLE_NAME), start = CoroutineStart.LAZY) {
                runLifecycle(config)
            }.also {
                lifecycleWorker = it
                started.set(true)
            }
        }
        beforeLifecycleStart()
        worker.start()
    }

    fun requestStop(reason: SenderStopReason) {
        val accepted = synchronized(resourcesLock) {
            started.get() &&
                !termination.isCompleted &&
                terminalDecision.compareAndSet(null, StopDecision(reason))
        }
        if (accepted) {
            scheduleCleanup()
        }
    }

    suspend fun awaitTermination(timeoutMillis: Long): SenderSnapshot? {
        require(timeoutMillis >= 0) { "Termination timeout must not be negative" }
        return withTimeoutOrNull(timeoutMillis) { termination.await() }
    }

    private suspend fun runLifecycle(config: TransportConfig) {
        try {
            if (shouldStop()) {
                scheduleCleanup()
                return
            }

            val sessionTransport = dependencies.createTransport(config)
            synchronized(resourcesLock) {
                transport = sessionTransport
            }
            val sessionCapture = createAndRegisterCapture()
            if (shouldStop()) {
                scheduleCleanup()
                return
            }

            publish(SenderEvent.ServiceStarted)
            publish(SenderEvent.TcpConnected)
            runBlockingIo(NEGOTIATION_NAME, sessionTransport::connectAndNegotiate)
            if (shouldStop()) {
                scheduleCleanup()
                return
            }

            publish(SenderEvent.HandshakeAccepted)
            runBlockingIo(CAPTURE_START_NAME, sessionCapture::start)

            val launched = synchronized(resourcesLock) {
                if (cleanupStarted || shouldStop()) {
                    false
                } else {
                    captureWorker = launchWorker(CAPTURE_WORKER_NAME, dependencies.captureDispatcher) {
                        captureLoop(sessionCapture)
                    }
                    senderWorker = launchWorker(SENDER_WORKER_NAME, dependencies.senderDispatcher) {
                        senderLoop(sessionTransport)
                    }
                    metricsPublisherWorker = launchWorker(
                        METRICS_PUBLISHER_NAME,
                        controlDispatcher,
                    ) {
                        metricsPublicationLoop()
                    }
                    true
                }
            }
            if (!launched) scheduleCleanup()
        } catch (failure: CancellationException) {
            if (!shouldStop()) recordFailure(failure)
        } catch (failure: Throwable) {
            if (!shouldStop()) recordFailure(failure)
        }
    }

    private fun launchWorker(
        name: String,
        dispatcher: CoroutineDispatcher,
        operation: suspend () -> Unit,
    ): Job =
        scope.launch(dispatcher + CoroutineName(name)) {
            try {
                operation()
            } catch (failure: CancellationException) {
                if (!shouldStop()) {
                    recordFailure(failure)
                }
            } catch (failure: Throwable) {
                if (!shouldStop()) {
                    recordFailure(failure)
                }
            }
        }

    private suspend fun captureLoop(source: PlaybackCaptureSource) {
        var observedOverflow = 0L
        while (currentCoroutineContext().isActive && !shouldStop()) {
            val slot = dependencies.framePool.acquireForCapture()
            val poolAfterAcquire = dependencies.framePool.metrics()
            val newOverflow = poolAfterAcquire.overflowDroppedFrames - observedOverflow
            observedOverflow = poolAfterAcquire.overflowDroppedFrames
            recordDrops(newOverflow)
            if (slot == null) {
                Thread.yield()
                continue
            }

            var captureOwned = true
            try {
                var offset = 0
                while (offset < PcmFrameSlot.PCM_BYTE_COUNT && !shouldStop()) {
                    val requested = PcmFrameSlot.PCM_BYTE_COUNT - offset
                    val count = source.read(slot.pcmBytes, offset, requested)
                    if (count !in 0..requested || count % PCM_FRAME_BYTES != 0) {
                        throw CaptureException(
                            "Playback capture returned invalid byte count $count for request $requested",
                        )
                    }
                    if (count < requested) stateMachine.metrics.recordShortRead()
                    if (count == 0) {
                        Thread.yield()
                    } else {
                        offset += count
                    }
                }
                if (offset != PcmFrameSlot.PCM_BYTE_COUNT || shouldStop()) return

                dependencies.framePool.publish(slot)
                captureOwned = false
                stateMachine.metrics.recordCaptured(PcmFrameSlot.PCM_BYTE_COUNT)
                stateMachine.metrics.observeQueueWatermark(dependencies.framePool.metrics().readyHighWatermark)
            } finally {
                if (captureOwned) dependencies.framePool.releaseFromCapture(slot)
            }
        }
    }

    private suspend fun senderLoop(sessionTransport: SenderTransport) {
        while (currentCoroutineContext().isActive && !shouldStop()) {
            val slot = dependencies.framePool.pollReady(dependencies.readyPollTimeoutMillis) ?: continue
            var sendFailure: Throwable? = null
            try {
                sessionTransport.sendPcm(slot.pcmBytes, PcmFrameSlot.PCM_BYTE_COUNT)
                stateMachine.metrics.recordSent(PcmFrameSlot.PCM_BYTE_COUNT)
            } catch (failure: Throwable) {
                sendFailure = failure
                recordDrops(1)
                throw failure
            } finally {
                try {
                    dependencies.framePool.releaseFromSender(slot)
                } catch (releaseFailure: Throwable) {
                    if (sendFailure == null) {
                        throw releaseFailure
                    }
                    suppress(sendFailure, releaseFailure)
                }
            }
        }
    }

    private suspend fun metricsPublicationLoop() {
        while (currentCoroutineContext().isActive && !shouldStop()) {
            dependencies.awaitMetricsPublication()
            publishMetricsIfStreaming()
        }
    }

    private fun publishMetricsIfStreaming() {
        synchronized(resourcesLock) {
            if (shouldStop() || termination.isCompleted) return
            val current = stateMachine.snapshot
            if (current.state == SenderState.STREAMING) {
                mutableSnapshots.value = current
            }
        }
    }

    private fun recordDrops(count: Long) {
        repeat(count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) {
            stateMachine.metrics.recordDropped(PcmFrameSlot.PCM_BYTE_COUNT)
        }
    }

    private fun recordFailure(failure: Throwable) {
        if (termination.isCompleted) return
        val failureDecision = FailureDecision(failureRecord(failure))
        if (terminalDecision.compareAndSet(null, failureDecision)) {
            if (failure is TransportException) stateMachine.metrics.recordTransportFailure()
            scheduleCleanup()
        } else {
            val winner = terminalDecision.get()
            if (winner is FailureDecision) suppress(winner.failure.cause, failure)
        }
    }

    private fun scheduleCleanup() {
        if (!cleanupScheduled.compareAndSet(false, true)) return
        scope.launch(controlDispatcher + CoroutineName(CLEANUP_NAME)) {
            cleanup()
        }
    }

    private suspend fun cleanup() {
        val currentWorker = currentCoroutineContext()[Job]
        val cleanupSnapshot = synchronized(resourcesLock) {
            cleanupStarted = true
            CleanupSnapshot(
                workers = listOfNotNull(
                    lifecycleWorker,
                    captureWorker,
                    senderWorker,
                    metricsPublisherWorker,
                ).filterNot { worker -> worker === currentWorker },
                stopWonDuringCaptureCreation =
                    lifecyclePhase == LifecyclePhase.CAPTURE_CREATION_PENDING &&
                        terminalDecision.get() is StopDecision,
            )
        }
        val workers = cleanupSnapshot.workers

        publishTerminalIntent()
        cleanupStep { closeTransport() }
        cleanupStep { stopCapture() }

        workers.forEach(Job::cancel)
        val joinedBeforeClose = joinWorkersBounded(workers)
        cleanupStep { closeCapture() }
        val joinedAfterClose = joinedBeforeClose || joinWorkersBounded(workers)
        if (joinedAfterClose) {
            finalizeCleanup()
        } else {
            if (!cleanupSnapshot.stopWonDuringCaptureCreation) {
                addCleanupFailure(
                    IllegalStateException(
                        "Sender lifecycle/workers remained active after two ${dependencies.workerJoinTimeoutMillis} ms waits",
                    ),
                )
            }
            finalizeWhenWorkersComplete(workers)
        }
    }

    private suspend fun joinWorkersBounded(workers: List<Job>): Boolean =
        withTimeoutOrNull(dependencies.workerJoinTimeoutMillis) {
            workers.joinAll()
            true
        } ?: false

    private fun finalizeWhenWorkersComplete(workers: List<Job>) {
        val incomplete = workers.filterNot(Job::isCompleted)
        if (incomplete.isEmpty()) {
            scheduleFinalization()
            return
        }

        val remaining = AtomicInteger(incomplete.size)
        incomplete.forEach { worker ->
            worker.invokeOnCompletion {
                if (remaining.decrementAndGet() == 0) scheduleFinalization()
            }
        }
    }

    private fun scheduleFinalization() {
        scope.launch(controlDispatcher + CoroutineName(FINALIZATION_NAME)) {
            finalizeCleanup()
        }
    }

    private suspend fun finalizeCleanup() {
        if (!finalizationStarted.compareAndSet(false, true)) return
        recordDrops(dependencies.framePool.metrics().readySlots.toLong())
        cleanupStep { dependencies.framePool.reset() }

        publishFailureDiscoveredDuringCleanup()
        publish(SenderEvent.CleanupCompleted)
        mutableSnapshots.value = stateMachine.snapshot
        termination.complete(mutableSnapshots.value)
        scope.cancel()
    }

    private suspend fun closeTransport() {
        val resource = synchronized(resourcesLock) {
            if (transportClosed) null else transport.also { transportClosed = true }
        } ?: return
        runBlockingCleanup(TRANSPORT_CLOSE_NAME, resource::close)
    }

    private suspend fun createAndRegisterCapture(): PlaybackCaptureSource {
        synchronized(resourcesLock) {
            lifecyclePhase = LifecyclePhase.CAPTURE_CREATION_PENDING
        }
        try {
            return withContext(
                NonCancellable + dependencies.captureDispatcher + CoroutineName(CAPTURE_FACTORY_NAME),
            ) {
                runCatching {
                    val created = try {
                        dependencies.createCapture()
                    } catch (failure: Throwable) {
                        synchronized(resourcesLock) {
                            lifecyclePhase = LifecyclePhase.OTHER
                        }
                        throw failure
                    }
                    val cleanupHasWon = synchronized(resourcesLock) {
                        lifecyclePhase = LifecyclePhase.OTHER
                        check(capture == null) { "Playback capture was already registered" }
                        capture = created
                        cleanupStarted || terminalDecision.get() != null
                    }
                    if (cleanupHasWon) {
                        cleanupStep { stopCapture() }
                        cleanupStep { closeCapture() }
                    }
                    created
                }
            }.getOrThrow()
        } finally {
            synchronized(resourcesLock) {
                if (lifecyclePhase == LifecyclePhase.CAPTURE_CREATION_PENDING) {
                    lifecyclePhase = LifecyclePhase.OTHER
                }
            }
        }
    }

    private suspend fun stopCapture() {
        val resource = synchronized(resourcesLock) {
            if (captureStopped) null else capture?.also { captureStopped = true }
        } ?: return
        runBlockingCleanup(CAPTURE_STOP_NAME, resource::stop)
    }

    private suspend fun closeCapture() {
        val resource = synchronized(resourcesLock) {
            if (captureClosed) null else capture?.also { captureClosed = true }
        } ?: return
        runBlockingCleanup(CAPTURE_CLOSE_NAME, resource::close)
    }

    private suspend fun <T> runBlockingIo(name: String, operation: () -> T): T {
        val outcome = withContext(dependencies.captureDispatcher + CoroutineName(name)) {
            runCatching(operation)
        }
        return outcome.getOrThrow()
    }

    private suspend fun <T> runBlockingCleanup(name: String, operation: () -> T): T {
        val outcome = withContext(dependencies.cleanupDispatcher + CoroutineName(name)) {
            runCatching(operation)
        }
        return outcome.getOrThrow()
    }

    private suspend fun cleanupStep(operation: suspend () -> Unit) {
        try {
            operation()
        } catch (failure: Throwable) {
            addCleanupFailure(failure)
        }
    }

    private fun addCleanupFailure(failure: Throwable) {
        when (val decision = checkNotNull(terminalDecision.get())) {
            is FailureDecision -> suppress(decision.failure.cause, failure)
            is StopDecision -> {
                val cleanupRecord = FailureRecord(
                    category = SenderFailureCategory.UNEXPECTED_INTERNAL,
                    message = failure.message ?: "Sender cleanup failed",
                    cause = failure,
                )
                if (!decision.cleanupFailure.compareAndSet(null, cleanupRecord)) {
                    decision.cleanupFailure.get()?.cause?.let { primary -> suppress(primary, failure) }
                }
            }
        }
    }

    private fun publishTerminalIntent() {
        when (val decision = checkNotNull(terminalDecision.get())) {
            is FailureDecision -> publish(decision.failure.event())
            is StopDecision -> publish(
                if (decision.reason == SenderStopReason.PROJECTION_REVOKED) {
                    SenderEvent.ProjectionRevoked
                } else {
                    SenderEvent.StopRequested
                },
            )
        }
    }

    private fun publishFailureDiscoveredDuringCleanup() {
        if (stateMachine.snapshot.state == SenderState.FAILED) return
        val decision = terminalDecision.get()
        if (decision is StopDecision) {
            decision.cleanupFailure.get()?.let { failure -> publish(failure.event()) }
        }
    }

    private fun publish(event: SenderEvent) {
        mutableSnapshots.value = stateMachine.on(event)
    }

    private fun failureRecord(failure: Throwable): FailureRecord {
        val category = when (failure) {
            is CaptureException -> SenderFailureCategory.CAPTURE_CAPABILITY
            is TransportException -> when (failure.kind) {
                TransportException.Kind.NETWORK -> SenderFailureCategory.CONNECTION
                TransportException.Kind.PROTOCOL -> SenderFailureCategory.PROTOCOL
                TransportException.Kind.NEGOTIATION_REJECTED -> SenderFailureCategory.HANDSHAKE_REJECTION
                TransportException.Kind.STATE -> SenderFailureCategory.UNEXPECTED_INTERNAL
            }
            else -> SenderFailureCategory.UNEXPECTED_INTERNAL
        }
        return FailureRecord(
            category = category,
            message = failure.message ?: "Sender session failed",
            cause = failure,
        )
    }

    private fun shouldStop(): Boolean =
        terminalDecision.get() != null || cleanupStarted

    private fun suppress(primary: Throwable, additional: Throwable) {
        if (primary !== additional) primary.addSuppressed(additional)
    }

    private data class FailureRecord(
        val category: SenderFailureCategory,
        val message: String,
        val cause: Throwable,
    ) {
        fun event(): SenderEvent.TerminalFailure =
            SenderEvent.TerminalFailure(category, message, cause)
    }

    private sealed interface TerminalDecision

    private data class CleanupSnapshot(
        val workers: List<Job>,
        val stopWonDuringCaptureCreation: Boolean,
    )

    private enum class LifecyclePhase {
        OTHER,
        CAPTURE_CREATION_PENDING,
    }

    private class StopDecision(
        val reason: SenderStopReason,
    ) : TerminalDecision {
        val cleanupFailure = AtomicReference<FailureRecord?>()
    }

    private class FailureDecision(
        val failure: FailureRecord,
    ) : TerminalDecision

    companion object {
        internal fun withLifecycleAdmissionHook(
            dependencies: SenderDependencies,
            beforeLifecycleStart: () -> Unit,
        ): SenderController = SenderController(dependencies, beforeLifecycleStart)

        private const val CONTROLLER_NAME = "sender-controller"
        private const val LIFECYCLE_NAME = "sender-controller-lifecycle"
        private const val NEGOTIATION_NAME = "sender-controller-negotiation"
        private const val CAPTURE_FACTORY_NAME = "sender-controller-capture-factory"
        private const val CAPTURE_START_NAME = "sender-controller-capture-start"
        private const val CAPTURE_WORKER_NAME = "sender-controller-capture-worker"
        private const val SENDER_WORKER_NAME = "sender-controller-sender-worker"
        private const val METRICS_PUBLISHER_NAME = "sender-controller-metrics-publisher"
        private const val CLEANUP_NAME = "sender-controller-cleanup"
        private const val FINALIZATION_NAME = "sender-controller-finalization"
        private const val TRANSPORT_CLOSE_NAME = "sender-controller-transport-close"
        private const val CAPTURE_STOP_NAME = "sender-controller-capture-stop"
        private const val CAPTURE_CLOSE_NAME = "sender-controller-capture-close"
        private const val PCM_FRAME_BYTES = 4
    }
}
