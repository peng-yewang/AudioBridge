package io.audiobridge.androidapp.session

import io.audiobridge.androidapp.buffer.PcmFramePool
import io.audiobridge.androidapp.capture.CaptureException
import io.audiobridge.androidapp.capture.PlaybackCaptureSource
import io.audiobridge.androidapp.network.SenderTransport
import io.audiobridge.androidapp.network.TransportConfig
import io.audiobridge.androidapp.network.TransportException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderControllerTest {
    @Test
    fun dependenciesRejectAWorkerDispatcherReusedForBlockingCleanup() {
        assertThrows(IllegalArgumentException::class.java) {
            SenderDependencies(
                createTransport = { error("unused") },
                createCapture = { error("unused") },
                ioDispatcher = Dispatchers.IO,
                cleanupDispatcher = Dispatchers.IO,
            )
        }
    }

    @Test(timeout = 10_000)
    fun negotiatesBeforeCaptureAndAccumulatesAlignedShortReadsIntoOneExactPacket() = withController {
        val events = synchronizedList()
        val capture = ScriptedCapture(
            frames = listOf(patternedFrame(7)),
            readChunks = intArrayOf(4, 4, 3_832),
            events = events,
        )
        val transport = FakeTransport(events = events, expectedSends = 1)
        val controller = controller(capture, transport)

        controller.start(CONFIG)
        assertTrue("PCM was not sent", transport.sent.await(3, TimeUnit.SECONDS))
        controller.requestStop(SenderStopReason.USER_REQUEST)
        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })

        assertEquals(SenderState.STOPPED, terminal.state)
        assertArrayEquals(patternedFrame(7), transport.frames.single())
        assertTrue(events.indexOf("transport-negotiate") < events.indexOf("capture-start"))
        assertEquals(1L, terminal.metrics.capturedFrames)
        assertEquals(1L, terminal.metrics.sentFrames)
        assertEquals(2L, terminal.metrics.shortReads)
        assertReleasedExactlyOnce(capture, transport)
        assertCleanupOrder(events)
    }

    @Test(timeout = 10_000)
    fun stopDiscardsAnIncompleteFrameWithoutSendingAPartialPacket() = withController {
        val complete = patternedFrame(11)
        val pool = PcmFramePool()
        val capture = ScriptedCapture(
            frames = listOf(complete, patternedFrame(12).copyOf(8)),
            readChunks = intArrayOf(3_840, 8),
            blockClose = true,
        )
        val transport = FakeTransport(expectedSends = 1)
        val controller = controller(capture, transport, pool)

        controller.start(CONFIG)
        assertTrue("Complete frame was not sent", transport.sent.await(3, TimeUnit.SECONDS))
        assertTrue("Partial frame was not read", capture.readCallsReached(2, 3_000))
        controller.requestStop(SenderStopReason.USER_REQUEST)
        assertTrue("Cleanup did not reach capture close", capture.closeEntered.await(3, TimeUnit.SECONDS))
        try {
            assertEquals("Incomplete capture slot was not returned before reset", 4, pool.metrics().freeSlots)
        } finally {
            capture.allowClose.countDown()
        }
        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })

        assertEquals(SenderState.STOPPED, terminal.state)
        assertEquals(1, transport.frames.size)
        assertArrayEquals(complete, transport.frames.single())
        assertEquals(1L, terminal.metrics.sentFrames)
        assertReleasedExactlyOnce(capture, transport)
    }

    @Test(timeout = 10_000)
    fun senderPreservesFrameOrderAndReleasesSlotsAfterEverySend() = withController {
        val expected = (1..3).map(::patternedFrame)
        val capture = ScriptedCapture(expected)
        val transport = FakeTransport(expectedSends = expected.size)
        val pool = PcmFramePool()
        val controller = controller(capture, transport, pool)

        controller.start(CONFIG)
        assertTrue("Frames were not sent", transport.sent.await(3, TimeUnit.SECONDS))
        controller.requestStop(SenderStopReason.USER_REQUEST)
        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })

        assertEquals(SenderState.STOPPED, terminal.state)
        assertEquals(expected.size, transport.frames.size)
        expected.zip(transport.frames).forEach { (wanted, actual) -> assertArrayEquals(wanted, actual) }
        assertEquals(4, pool.metrics().freeSlots)
        assertEquals(0, pool.metrics().readySlots)
        assertReleasedExactlyOnce(capture, transport)
    }

    @Test(timeout = 10_000)
    fun capturePressureReportsOverflowDropsWithoutTearingCleanup() = withController {
        val capture = ScriptedCapture((0 until 32).map(::patternedFrame))
        val transport = FakeTransport(blockFirstSend = true)
        val pool = PcmFramePool()
        val controller = controller(capture, transport, pool)

        controller.start(CONFIG)
        assertTrue("Sender never entered the blocked send", transport.sendEntered.await(3, TimeUnit.SECONDS))
        assertTrue("Capture did not produce pressure", capture.readCallsReached(32, 3_000))
        controller.requestStop(SenderStopReason.USER_REQUEST)
        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })

        assertEquals(SenderState.STOPPED, terminal.state)
        assertTrue("Expected overflow drops", terminal.metrics.droppedFrames > 0)
        assertEquals(terminal.metrics.droppedFrames * 3_840, terminal.metrics.droppedBytes)
        assertTrue(terminal.metrics.queueWatermark in 1..4)
        assertEquals(4, pool.metrics().freeSlots)
        assertReleasedExactlyOnce(capture, transport)
    }

    @Test(timeout = 10_000)
    fun handshakeRejectionFailsBeforeCaptureStartsAndClosesEveryResourceOnce() = withController {
        val rejection = TransportException(
            TransportException.Kind.NEGOTIATION_REJECTED,
            "unsupported",
        )
        val capture = ScriptedCapture(emptyList())
        val transport = FakeTransport(connectFailure = rejection)
        val controller = controller(capture, transport)

        controller.start(CONFIG)
        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })

        assertEquals(SenderState.FAILED, terminal.state)
        assertEquals(SenderFailureCategory.HANDSHAKE_REJECTION, terminal.failureCategory)
        assertSame(rejection, terminal.failureCause)
        assertEquals(0, capture.startCalls.get())
        assertReleasedExactlyOnce(capture, transport)
    }

    @Test(timeout = 10_000)
    fun captureStartFailureBecomesCaptureCapabilityFailure() = withController {
        val failure = CaptureException("capture unavailable")
        val capture = ScriptedCapture(emptyList(), startFailure = failure)
        val transport = FakeTransport()
        val controller = controller(capture, transport)

        controller.start(CONFIG)
        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })

        assertEquals(SenderState.FAILED, terminal.state)
        assertEquals(SenderFailureCategory.CAPTURE_CAPABILITY, terminal.failureCategory)
        assertSame(failure, terminal.failureCause)
        assertReleasedExactlyOnce(capture, transport)
    }

    @Test(timeout = 10_000)
    fun captureFactoryFailureStillClosesTheAlreadyCreatedTransport() = withController {
        val failure = CaptureException("capture factory failed")
        val unusedCapture = ScriptedCapture(emptyList())
        val transport = FakeTransport()
        val controller = controller(
            unusedCapture,
            transport,
            createCapture = { throw failure },
        )

        controller.start(CONFIG)
        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })

        assertEquals(SenderState.FAILED, terminal.state)
        assertEquals(SenderFailureCategory.CAPTURE_CAPABILITY, terminal.failureCategory)
        assertSame(failure, terminal.failureCause)
        assertEquals(1, transport.closeCalls.get())
        assertEquals(0, unusedCapture.stopCalls.get())
        assertEquals(0, unusedCapture.closeCalls.get())
    }

    @Test(timeout = 10_000)
    fun captureReadFailureBecomesCaptureCapabilityFailure() = withController {
        val failure = CaptureException("read failed")
        val capture = ScriptedCapture(emptyList(), readFailure = failure)
        val transport = FakeTransport()
        val controller = controller(capture, transport)

        controller.start(CONFIG)
        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })

        assertEquals(SenderState.FAILED, terminal.state)
        assertEquals(SenderFailureCategory.CAPTURE_CAPABILITY, terminal.failureCategory)
        assertSame(failure, terminal.failureCause)
        assertReleasedExactlyOnce(capture, transport)
    }

    @Test(timeout = 10_000)
    fun sendFailureIsTheVisibleConnectionFailureAndCountsTransportFailure() = withController {
        val failure = TransportException(TransportException.Kind.NETWORK, "send failed")
        val capture = ScriptedCapture(listOf(patternedFrame(21)))
        val transport = FakeTransport(sendFailure = failure)
        val controller = controller(capture, transport)

        controller.start(CONFIG)
        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })

        assertEquals(SenderState.FAILED, terminal.state)
        assertEquals(SenderFailureCategory.CONNECTION, terminal.failureCategory)
        assertSame(failure, terminal.failureCause)
        assertEquals(1L, terminal.metrics.transportFailures)
        assertReleasedExactlyOnce(capture, transport)
    }

    @Test(timeout = 10_000)
    fun userAndProjectionStopsAreNormalAndRepeatedRequestsDoNotRepeatCleanup() {
        listOf(SenderStopReason.USER_REQUEST, SenderStopReason.PROJECTION_REVOKED).forEach { reason ->
            withController {
                val capture = ScriptedCapture(emptyList())
                val transport = FakeTransport()
                val controller = controller(capture, transport)

                controller.start(CONFIG)
                assertTrue("Capture did not start", capture.started.await(3, TimeUnit.SECONDS))
                controller.requestStop(reason)
                controller.requestStop(reason)
                controller.requestStop(SenderStopReason.USER_REQUEST)
                val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })

                assertEquals(SenderState.STOPPED, terminal.state)
                assertReleasedExactlyOnce(capture, transport)
            }
        }
    }

    @Test(timeout = 10_000)
    fun startAndStopStayNonblockingWhileHandshakeIsBlocked() = withController {
        val capture = ScriptedCapture(emptyList())
        val transport = FakeTransport(blockNegotiation = true)
        val controller = controller(capture, transport)

        controller.start(CONFIG)
        assertTrue("Handshake did not block", transport.connectEntered.await(3, TimeUnit.SECONDS))
        controller.requestStop(SenderStopReason.USER_REQUEST)
        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })

        assertEquals(SenderState.STOPPED, terminal.state)
        assertEquals(0, capture.startCalls.get())
        assertReleasedExactlyOnce(capture, transport)
    }

    @Test(timeout = 10_000)
    fun dedicatedCleanupDispatcherUnblocksHandshakeWhenWorkerIoHasOneLane() {
        val controlExecutor = Executors.newSingleThreadExecutor()
        val workerIoExecutor = Executors.newSingleThreadExecutor()
        val cleanupExecutor = Executors.newSingleThreadExecutor()
        val controlDispatcher = controlExecutor.asCoroutineDispatcher()
        val workerIoDispatcher = workerIoExecutor.asCoroutineDispatcher()
        val cleanupDispatcher = cleanupExecutor.asCoroutineDispatcher()
        val capture = ScriptedCapture(emptyList())
        val transport = FakeTransport(blockNegotiation = true)
        val controller = SenderController(
            SenderDependencies(
                createTransport = { transport },
                createCapture = { capture },
                controlDispatcher = controlDispatcher,
                ioDispatcher = workerIoDispatcher,
                cleanupDispatcher = cleanupDispatcher,
                workerJoinTimeoutMillis = 500,
                readyPollTimeoutMillis = 5,
            ),
        )

        try {
            controller.start(CONFIG)
            assertTrue("Handshake did not occupy the only worker IO lane", transport.connectEntered.await(3, TimeUnit.SECONDS))
            controller.requestStop(SenderStopReason.USER_REQUEST)
            val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })

            assertEquals(SenderState.STOPPED, terminal.state)
            assertReleasedExactlyOnce(capture, transport)
        } finally {
            controlDispatcher.close()
            workerIoDispatcher.close()
            cleanupDispatcher.close()
            controlExecutor.shutdownNow()
            workerIoExecutor.shutdownNow()
            cleanupExecutor.shutdownNow()
            assertTrue(controlExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(workerIoExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(cleanupExecutor.awaitTermination(2, TimeUnit.SECONDS))
        }
    }

    @Test(timeout = 10_000)
    fun joinTimeoutDefersPoolResetAndTerminationUntilTheLastWorkerActuallyExits() = withController {
        val capture = UncooperativeCapture()
        val transport = FakeTransport()
        val pool = PcmFramePool()
        val controller = controller(
            capture,
            transport,
            pool,
            workerJoinTimeoutMillis = 50,
        )

        controller.start(CONFIG)
        assertTrue("Capture worker did not enter its blocking read", capture.readEntered.await(3, TimeUnit.SECONDS))
        controller.requestStop(SenderStopReason.USER_REQUEST)
        assertTrue("Cleanup did not close capture after bounded join", capture.closeEntered.await(3, TimeUnit.SECONDS))

        assertNull(runBlocking { controller.awaitTermination(200) })
        assertEquals("Pool reset while capture still owned a slot", 3, pool.metrics().freeSlots)

        capture.allowRead.countDown()
        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })
        assertEquals(SenderState.FAILED, terminal.state)
        assertEquals(SenderFailureCategory.UNEXPECTED_INTERNAL, terminal.failureCategory)
        assertEquals(4, pool.metrics().freeSlots)
        assertReleasedExactlyOnce(capture, transport)
    }

    @Test(timeout = 5_000)
    fun immediateStopCannotOvertakeTheLifecycleOnAMultithreadedControlDispatcher() {
        FirstDispatchGate().use { controlDispatcher ->
            val controller = SenderController(
                SenderDependencies(
                    createTransport = { error("Transport must not be created after immediate stop") },
                    createCapture = { error("Capture must not be created after immediate stop") },
                    controlDispatcher = controlDispatcher,
                    ioDispatcher = Dispatchers.IO,
                ),
            )

            controller.start(CONFIG)
            assertTrue(controlDispatcher.firstDispatch.await(1, TimeUnit.SECONDS))
            controller.requestStop(SenderStopReason.USER_REQUEST)
            controlDispatcher.releaseFirst()

            val terminal = requireNotNull(runBlocking { controller.awaitTermination(1_000) })
            assertEquals(SenderState.STOPPED, terminal.state)
        }
    }

    @Test(timeout = 10_000)
    fun stopThatWinsTheTerminalRaceCannotBeOverriddenByAPrecheckedWorkerFailure() = withController {
        val failure = BlockingMessageFailure()
        val capture = BlockingStopCapture()
        val transport = FakeTransport(sendFailure = failure)
        val controller = controller(capture, transport)

        controller.start(CONFIG)
        assertTrue("Worker failure did not reach terminal mapping", failure.messageRequested.await(3, TimeUnit.SECONDS))
        controller.requestStop(SenderStopReason.USER_REQUEST)
        assertTrue("Cleanup did not reach capture stop", capture.stopEntered.await(3, TimeUnit.SECONDS))
        failure.allowMessage.countDown()
        capture.allowStop.countDown()
        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })

        assertEquals(SenderState.STOPPED, terminal.state)
        assertEquals(null, terminal.failureCause)
        assertReleasedExactlyOnce(capture, transport)
    }

    @Test(timeout = 10_000)
    fun cleanupFailuresAreSuppressedWithoutReplacingTheFirstWorkerFailure() = withController {
        val events = synchronizedList()
        val primary = TransportException(TransportException.Kind.NETWORK, "primary send failure")
        val closeTransport = IllegalStateException("close transport")
        val stopCapture = IllegalStateException("stop capture")
        val closeCapture = IllegalStateException("close capture")
        val capture = ScriptedCapture(
            frames = listOf(patternedFrame(31)),
            stopFailure = stopCapture,
            closeFailure = closeCapture,
            events = events,
        )
        val transport = FakeTransport(
            sendFailure = primary,
            closeFailure = closeTransport,
            events = events,
        )
        val controller = controller(capture, transport)

        controller.start(CONFIG)
        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })

        assertEquals(SenderState.FAILED, terminal.state)
        assertSame(primary, terminal.failureCause)
        assertEquals(
            setOf(closeTransport, stopCapture, closeCapture),
            primary.suppressed.toSet(),
        )
        assertReleasedExactlyOnce(capture, transport)
        assertCleanupOrder(events)
    }

    @Test(timeout = 10_000)
    fun firstCleanupFailureTurnsANormalStopIntoInternalFailureAndSuppressesTheRest() = withController {
        val closeTransport = IllegalStateException("close transport")
        val stopCapture = IllegalStateException("stop capture")
        val closeCapture = IllegalStateException("close capture")
        val capture = ScriptedCapture(
            frames = emptyList(),
            stopFailure = stopCapture,
            closeFailure = closeCapture,
        )
        val transport = FakeTransport(closeFailure = closeTransport)
        val controller = controller(capture, transport)

        controller.start(CONFIG)
        assertTrue("Capture did not start", capture.started.await(3, TimeUnit.SECONDS))
        controller.requestStop(SenderStopReason.USER_REQUEST)
        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })

        assertEquals(SenderState.FAILED, terminal.state)
        assertEquals(SenderFailureCategory.UNEXPECTED_INTERNAL, terminal.failureCategory)
        assertSame(closeTransport, terminal.failureCause)
        assertEquals(setOf(stopCapture, closeCapture), closeTransport.suppressed.toSet())
        assertReleasedExactlyOnce(capture, transport)
    }

    private class ControllerFixture : AutoCloseable {
        private val controlExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "sender-controller-control-unit").apply { isDaemon = false }
        }
        private val ioExecutor = Executors.newFixedThreadPool(3) { runnable ->
            Thread(runnable, "sender-controller-io-unit-${THREAD_SEQUENCE.incrementAndGet()}").apply {
                isDaemon = false
            }
        }
        private val cleanupExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "sender-controller-cleanup-unit").apply { isDaemon = false }
        }
        private val controlDispatcher: ExecutorCoroutineDispatcher = controlExecutor.asCoroutineDispatcher()
        private val ioDispatcher: ExecutorCoroutineDispatcher = ioExecutor.asCoroutineDispatcher()
        private val cleanupDispatcher: ExecutorCoroutineDispatcher = cleanupExecutor.asCoroutineDispatcher()

        fun controller(
            capture: PlaybackCaptureSource,
            transport: SenderTransport,
            pool: PcmFramePool = PcmFramePool(),
            createCapture: () -> PlaybackCaptureSource = { capture },
            workerJoinTimeoutMillis: Long = 1_000,
        ): SenderController =
            SenderController(
                SenderDependencies(
                    createTransport = { transport },
                    createCapture = createCapture,
                    controlDispatcher = controlDispatcher,
                    ioDispatcher = ioDispatcher,
                    cleanupDispatcher = cleanupDispatcher,
                    framePool = pool,
                    workerJoinTimeoutMillis = workerJoinTimeoutMillis,
                    readyPollTimeoutMillis = 5,
                ),
            )

        override fun close() {
            controlDispatcher.close()
            ioDispatcher.close()
            cleanupDispatcher.close()
            controlExecutor.shutdownNow()
            ioExecutor.shutdownNow()
            cleanupExecutor.shutdownNow()
            assertTrue(controlExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(ioExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(cleanupExecutor.awaitTermination(2, TimeUnit.SECONDS))
        }
    }

    private class ScriptedCapture(
        frames: List<ByteArray>,
        private val readChunks: IntArray = intArrayOf(3_840),
        private val startFailure: Throwable? = null,
        private val readFailure: Throwable? = null,
        private val stopFailure: Throwable? = null,
        private val closeFailure: Throwable? = null,
        private val blockClose: Boolean = false,
        private val events: MutableList<String> = synchronizedList(),
    ) : PlaybackCaptureSource {
        private val bytes = frames.fold(ByteArray(0)) { accumulated, frame -> accumulated + frame }
        private val stopped = CountDownLatch(1)
        private val readLock = ReentrantLock()
        private val readChanged = readLock.newCondition()
        private var position = 0
        private var chunkIndex = 0
        val started = CountDownLatch(1)
        val closeEntered = CountDownLatch(1)
        val allowClose = CountDownLatch(1)
        val startCalls = AtomicInteger()
        val stopCalls = AtomicInteger()
        val closeCalls = AtomicInteger()
        private val reads = AtomicInteger()

        override fun start() {
            events += "capture-start"
            startCalls.incrementAndGet()
            startFailure?.let { throw it }
            started.countDown()
        }

        override fun read(destination: ByteArray, offset: Int, length: Int): Int {
            readFailure?.let { throw it }
            readLock.withLock {
                reads.incrementAndGet()
                readChanged.signalAll()
            }
            if (position >= bytes.size) {
                stopped.await()
                throw CaptureException("stopped")
            }
            val configured = readChunks[chunkIndex.coerceAtMost(readChunks.lastIndex)]
            chunkIndex++
            val count = minOf(configured, length, bytes.size - position)
            check(count % 4 == 0)
            bytes.copyInto(destination, offset, position, position + count)
            position += count
            return count
        }

        override fun stop() {
            events += "capture-stop"
            stopCalls.incrementAndGet()
            stopped.countDown()
            stopFailure?.let { throw it }
        }

        override fun close() {
            events += "capture-close"
            closeCalls.incrementAndGet()
            stopped.countDown()
            closeEntered.countDown()
            if (blockClose) {
                check(allowClose.await(3, TimeUnit.SECONDS)) { "Timed out waiting to finish capture close" }
            }
            closeFailure?.let { throw it }
        }

        fun readCallsReached(expected: Int, timeoutMillis: Long): Boolean {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
            readLock.withLock {
                while (reads.get() < expected) {
                    val remaining = deadline - System.nanoTime()
                    if (remaining <= 0) return false
                    readChanged.awaitNanos(remaining)
                }
            }
            return true
        }
    }

    private class FakeTransport(
        private val connectFailure: Throwable? = null,
        private val sendFailure: Throwable? = null,
        private val closeFailure: Throwable? = null,
        expectedSends: Int = 0,
        private val blockNegotiation: Boolean = false,
        private val blockFirstSend: Boolean = false,
        private val events: MutableList<String> = synchronizedList(),
    ) : SenderTransport {
        val frames = Collections.synchronizedList(mutableListOf<ByteArray>())
        val connectEntered = CountDownLatch(1)
        val sendEntered = CountDownLatch(1)
        val sent = CountDownLatch(expectedSends)
        val closeCalls = AtomicInteger()
        private val closed = CountDownLatch(1)

        override fun connectAndNegotiate() {
            events += "transport-negotiate"
            connectEntered.countDown()
            if (blockNegotiation) {
                closed.await()
                throw TransportException(TransportException.Kind.STATE, "closed")
            }
            connectFailure?.let { throw it }
        }

        override fun sendPcm(pcmBytes: ByteArray, length: Int) {
            assertEquals(3_840, length)
            assertEquals(3_840, pcmBytes.size)
            sendEntered.countDown()
            if (blockFirstSend && frames.isEmpty()) {
                closed.await()
                return
            }
            sendFailure?.let { throw it }
            frames += pcmBytes.copyOf(length)
            sent.countDown()
        }

        override fun close() {
            events += "transport-close"
            closeCalls.incrementAndGet()
            closed.countDown()
            closeFailure?.let { throw it }
        }
    }

    private class BlockingMessageFailure : IllegalStateException() {
        val messageRequested = CountDownLatch(1)
        val allowMessage = CountDownLatch(1)

        override val message: String
            get() {
                messageRequested.countDown()
                check(allowMessage.await(3, TimeUnit.SECONDS)) { "Timed out waiting to expose failure message" }
                return "racing failure"
            }
    }

    private class BlockingStopCapture : PlaybackCaptureSource {
        val stopEntered = CountDownLatch(1)
        val allowStop = CountDownLatch(1)
        val stopCalls = AtomicInteger()
        val closeCalls = AtomicInteger()
        private val stopped = CountDownLatch(1)
        private val reads = AtomicInteger()

        override fun start() = Unit

        override fun read(destination: ByteArray, offset: Int, length: Int): Int {
            if (reads.getAndIncrement() == 0) {
                patternedFrame(91).copyInto(destination, offset)
                return length
            }
            stopped.await()
            throw CaptureException("stopped")
        }

        override fun stop() {
            stopCalls.incrementAndGet()
            stopEntered.countDown()
            check(allowStop.await(3, TimeUnit.SECONDS)) { "Timed out waiting to finish capture stop" }
            stopped.countDown()
        }

        override fun close() {
            closeCalls.incrementAndGet()
            stopped.countDown()
        }
    }

    private class UncooperativeCapture : PlaybackCaptureSource {
        val readEntered = CountDownLatch(1)
        val allowRead = CountDownLatch(1)
        val closeEntered = CountDownLatch(1)
        val stopCalls = AtomicInteger()
        val closeCalls = AtomicInteger()

        override fun start() = Unit

        override fun read(destination: ByteArray, offset: Int, length: Int): Int {
            readEntered.countDown()
            check(allowRead.await(3, TimeUnit.SECONDS)) { "Timed out waiting to release capture read" }
            patternedFrame(101).copyInto(destination, offset, endIndex = minOf(length, 3_840))
            return minOf(length, 3_840)
        }

        override fun stop() {
            stopCalls.incrementAndGet()
        }

        override fun close() {
            closeCalls.incrementAndGet()
            closeEntered.countDown()
        }
    }

    private class FirstDispatchGate : CoroutineDispatcher(), AutoCloseable {
        private val first = AtomicBoolean(true)
        private val held = AtomicReference<Runnable?>()
        private val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "sender-controller-reordering-control").apply { isDaemon = false }
        }
        val firstDispatch = CountDownLatch(1)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (first.compareAndSet(true, false)) {
                held.set(block)
                firstDispatch.countDown()
            } else {
                executor.execute(block)
            }
        }

        fun releaseFirst() {
            executor.execute(requireNotNull(held.getAndSet(null)))
        }

        override fun close() {
            held.getAndSet(null)?.let(executor::execute)
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS))
        }
    }

    companion object {
        private val CONFIG = TransportConfig("receiver.test", 42_000)
        private val THREAD_SEQUENCE = AtomicInteger()

        private fun <T> withController(block: ControllerFixture.() -> T): T =
            ControllerFixture().use(block)

        private fun patternedFrame(id: Int): ByteArray =
            ByteArray(3_840) { index -> ((id ushr ((index and 3) * 8)) and 0xFF).toByte() }

        private fun synchronizedList(): MutableList<String> =
            Collections.synchronizedList(mutableListOf())

        private fun assertReleasedExactlyOnce(capture: ScriptedCapture, transport: FakeTransport) {
            assertEquals(1, transport.closeCalls.get())
            assertEquals(1, capture.stopCalls.get())
            assertEquals(1, capture.closeCalls.get())
        }

        private fun assertReleasedExactlyOnce(capture: BlockingStopCapture, transport: FakeTransport) {
            assertEquals(1, transport.closeCalls.get())
            assertEquals(1, capture.stopCalls.get())
            assertEquals(1, capture.closeCalls.get())
        }

        private fun assertReleasedExactlyOnce(capture: UncooperativeCapture, transport: FakeTransport) {
            assertEquals(1, transport.closeCalls.get())
            assertEquals(1, capture.stopCalls.get())
            assertEquals(1, capture.closeCalls.get())
        }

        private fun assertCleanupOrder(events: List<String>) {
            assertTrue(events.indexOf("transport-close") < events.indexOf("capture-stop"))
            assertTrue(events.indexOf("capture-stop") < events.indexOf("capture-close"))
        }
    }
}
