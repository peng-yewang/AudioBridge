package io.audiobridge.androidapp.session

import io.audiobridge.androidapp.buffer.PcmFramePool
import io.audiobridge.androidapp.capture.CaptureException
import io.audiobridge.androidapp.capture.PlaybackCaptureSource
import io.audiobridge.androidapp.network.SenderTransport
import io.audiobridge.androidapp.network.TransportConfig
import io.audiobridge.androidapp.network.TransportException
import io.audiobridge.androidapp.ui.SenderStatusStore
import io.audiobridge.androidapp.ui.senderScreenState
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
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderControllerTest {
    @Test
    fun dependenciesRejectDifferentCaptureAndCleanupWrappersOverTheSameExecutor() {
        val sharedExecutor = Executors.newSingleThreadExecutor()
        val controlExecutor = Executors.newSingleThreadExecutor()
        val senderExecutor = Executors.newSingleThreadExecutor()
        val captureDispatcher = sharedExecutor.asCoroutineDispatcher()
        val cleanupDispatcher = sharedExecutor.asCoroutineDispatcher()
        val controlDispatcher = controlExecutor.asCoroutineDispatcher()
        val senderDispatcher = senderExecutor.asCoroutineDispatcher()

        try {
            assertThrows(IllegalArgumentException::class.java) {
                SenderDependencies(
                    createTransport = { error("unused") },
                    createCapture = { error("unused") },
                    controlDispatcher = controlDispatcher,
                    captureDispatcher = captureDispatcher,
                    senderDispatcher = senderDispatcher,
                    cleanupDispatcher = cleanupDispatcher,
                )
            }
        } finally {
            captureDispatcher.close()
            cleanupDispatcher.close()
            controlDispatcher.close()
            senderDispatcher.close()
            sharedExecutor.shutdownNow()
            controlExecutor.shutdownNow()
            senderExecutor.shutdownNow()
            assertTrue(sharedExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(controlExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(senderExecutor.awaitTermination(2, TimeUnit.SECONDS))
        }
    }

    @Test
    fun dependenciesRejectDifferentControlAndCaptureWrappersOverTheSameExecutor() {
        val sharedExecutor = Executors.newSingleThreadExecutor()
        val senderExecutor = Executors.newSingleThreadExecutor()
        val cleanupExecutor = Executors.newSingleThreadExecutor()
        val controlDispatcher = sharedExecutor.asCoroutineDispatcher()
        val captureDispatcher = sharedExecutor.asCoroutineDispatcher()
        val senderDispatcher = senderExecutor.asCoroutineDispatcher()
        val cleanupDispatcher = cleanupExecutor.asCoroutineDispatcher()

        try {
            assertThrows(IllegalArgumentException::class.java) {
                SenderDependencies(
                    createTransport = { error("unused") },
                    createCapture = { error("unused") },
                    controlDispatcher = controlDispatcher,
                    captureDispatcher = captureDispatcher,
                    senderDispatcher = senderDispatcher,
                    cleanupDispatcher = cleanupDispatcher,
                )
            }
        } finally {
            controlDispatcher.close()
            captureDispatcher.close()
            senderDispatcher.close()
            cleanupDispatcher.close()
            sharedExecutor.shutdownNow()
            senderExecutor.shutdownNow()
            cleanupExecutor.shutdownNow()
            assertTrue(sharedExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(senderExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(cleanupExecutor.awaitTermination(2, TimeUnit.SECONDS))
        }
    }

    @Test
    fun dependenciesRejectDifferentCaptureAndSenderWrappersOverTheSameExecutor() {
        val sharedExecutor = Executors.newSingleThreadExecutor()
        val controlExecutor = Executors.newSingleThreadExecutor()
        val cleanupExecutor = Executors.newSingleThreadExecutor()
        val captureDispatcher = sharedExecutor.asCoroutineDispatcher()
        val senderDispatcher = sharedExecutor.asCoroutineDispatcher()
        val controlDispatcher = controlExecutor.asCoroutineDispatcher()
        val cleanupDispatcher = cleanupExecutor.asCoroutineDispatcher()

        try {
            assertThrows(IllegalArgumentException::class.java) {
                SenderDependencies(
                    createTransport = { error("unused") },
                    createCapture = { error("unused") },
                    controlDispatcher = controlDispatcher,
                    captureDispatcher = captureDispatcher,
                    senderDispatcher = senderDispatcher,
                    cleanupDispatcher = cleanupDispatcher,
                )
            }
        } finally {
            captureDispatcher.close()
            senderDispatcher.close()
            controlDispatcher.close()
            cleanupDispatcher.close()
            sharedExecutor.shutdownNow()
            controlExecutor.shutdownNow()
            cleanupExecutor.shutdownNow()
            assertTrue(sharedExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(controlExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(cleanupExecutor.awaitTermination(2, TimeUnit.SECONDS))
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
        assertEquals(
            terminal.metrics.capturedFrames,
            terminal.metrics.sentFrames + terminal.metrics.droppedFrames,
        )
        assertEquals(terminal.metrics.droppedFrames * 3_840, terminal.metrics.droppedBytes)
        assertTrue(terminal.metrics.queueWatermark in 1..4)
        assertEquals(4, pool.metrics().freeSlots)
        assertReleasedExactlyOnce(capture, transport)
    }

    @Test(timeout = 10_000)
    fun metricsTickPublishesStreamingSentDropsAndWatermarkThroughStoreBeforeTermination() = withController {
        val ticks = Channel<Unit>(Channel.UNLIMITED)
        val publicationWaits = AtomicInteger()
        val finalPublicationWaitEntered = CountDownLatch(1)
        val publisherCancelled = AtomicBoolean()
        val capture = ScriptedCapture((0 until 32).map(::patternedFrame))
        val transport = ReleasableFirstSendTransport()
        val controller = controller(
            capture = capture,
            transport = transport,
            awaitMetricsPublication = {
                if (publicationWaits.incrementAndGet() == 1) {
                    ticks.receive()
                } else {
                    finalPublicationWaitEntered.countDown()
                    try {
                        awaitCancellation()
                    } finally {
                        publisherCancelled.set(true)
                    }
                }
            },
        )
        val store = SenderStatusStore()

        runBlocking {
            val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                controller.snapshots.collect(store::publish)
            }
            try {
                controller.start(CONFIG)
                assertTrue("Sender never entered the gated send", transport.sendEntered.await(3, TimeUnit.SECONDS))
                assertTrue("Capture did not create queue pressure", capture.readCallsReached(32, 3_000))
                transport.allowFirstSend.countDown()
                assertTrue("No frame was sent before the metrics tick", transport.sent.await(3, TimeUnit.SECONDS))

                ticks.send(Unit)
                val active = withTimeout(3_000) {
                    store.status.first { status ->
                        status.snapshot.state == SenderState.STREAMING &&
                            status.snapshot.metrics.sentFrames > 0 &&
                            status.snapshot.metrics.droppedFrames > 0 &&
                            status.snapshot.metrics.queueWatermark > 0
                    }
                }
                val view = senderScreenState(active)

                assertEquals(SenderState.STREAMING, view.state)
                assertTrue(view.sentFrames > 0)
                assertTrue(view.droppedFrames > 0)
                assertTrue(view.queueWatermark > 0)
                assertTrue(
                    "Metrics publisher did not enter its next bounded wait",
                    finalPublicationWaitEntered.await(3, TimeUnit.SECONDS),
                )

                controller.requestStop(SenderStopReason.USER_REQUEST)
                val terminal = requireNotNull(controller.awaitTermination(3_000))
                assertTrue("Termination completed before metrics publisher cancellation", publisherCancelled.get())
                assertEquals(terminal, controller.snapshots.value)
            } finally {
                controller.requestStop(SenderStopReason.USER_REQUEST)
                controller.awaitTermination(3_000)
                collector.cancelAndJoin()
                ticks.close()
            }
        }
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
    fun userStopClosesTransportWhileFactoryIsBlockedThenCleansLateCaptureExactlyOnce() =
        withController {
            val factoryEntered = CountDownLatch(1)
            val allowFactoryReturn = CountDownLatch(1)
            val factoryThread = AtomicReference<String?>()
            val capture = ScriptedCapture(emptyList())
            val transport = FakeTransport()
            val controller = controller(
                capture,
                transport,
                createCapture = {
                    factoryThread.set(Thread.currentThread().name)
                    factoryEntered.countDown()
                    check(allowFactoryReturn.await(3, TimeUnit.SECONDS)) {
                        "Timed out waiting to return the late capture"
                    }
                    capture
                },
            )

            controller.start(CONFIG)
            assertTrue("Capture factory did not block", factoryEntered.await(3, TimeUnit.SECONDS))
            controller.requestStop(SenderStopReason.USER_REQUEST)
            try {
                assertTrue(
                    "Cleanup could not close transport while capture factory was blocked",
                    transport.closeEntered.await(1, TimeUnit.SECONDS),
                )
                assertNull(runBlocking { controller.awaitTermination(100) })
                assertEquals(SenderState.STOPPING, controller.snapshot.state)
            } finally {
                allowFactoryReturn.countDown()
            }

            val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })
            assertEquals(SenderState.STOPPED, terminal.state)
            assertTrue(factoryThread.get()?.startsWith("sender-controller-capture-unit") == true)
            assertEquals(0, capture.startCalls.get())
            assertEquals(1, capture.stopCalls.get())
            assertEquals(1, capture.closeCalls.get())
            assertEquals(1, transport.closeCalls.get())
        }

    @Test(timeout = 10_000)
    fun projectionRevocationClosesTransportAndWaitsForBlockedFactoryToThrow() = withController {
        val factoryEntered = CountDownLatch(1)
        val allowFactoryThrow = CountDownLatch(1)
        val factoryThread = AtomicReference<String?>()
        val failure = CaptureException("late capture factory failure")
        val unusedCapture = ScriptedCapture(emptyList())
        val transport = FakeTransport()
        val controller = controller(
            unusedCapture,
            transport,
            createCapture = {
                factoryThread.set(Thread.currentThread().name)
                factoryEntered.countDown()
                check(allowFactoryThrow.await(3, TimeUnit.SECONDS)) {
                    "Timed out waiting to throw from the capture factory"
                }
                throw failure
            },
        )

        controller.start(CONFIG)
        assertTrue("Capture factory did not block", factoryEntered.await(3, TimeUnit.SECONDS))
        controller.requestStop(SenderStopReason.PROJECTION_REVOKED)
        try {
            assertTrue(
                "Cleanup could not close transport while capture factory was blocked",
                transport.closeEntered.await(1, TimeUnit.SECONDS),
            )
            assertNull(runBlocking { controller.awaitTermination(100) })
            assertEquals(SenderState.STOPPING, controller.snapshot.state)
        } finally {
            allowFactoryThrow.countDown()
        }

        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })
        assertEquals(SenderState.STOPPED, terminal.state)
        assertTrue(factoryThread.get()?.startsWith("sender-controller-capture-unit") == true)
        assertEquals(1, transport.closeCalls.get())
        assertEquals(0, unusedCapture.startCalls.get())
        assertEquals(0, unusedCapture.stopCalls.get())
        assertEquals(0, unusedCapture.closeCalls.get())
    }

    @Test(timeout = 10_000)
    fun userStopRemainsStoppedWhenCaptureFactoryReturnsAfterBothJoinWindows() =
        withController {
            val factoryEntered = CountDownLatch(1)
            val allowFactoryReturn = CountDownLatch(1)
            val pool = poolWithResetMarker()
            val capture = ScriptedCapture(emptyList())
            val transport = FakeTransport()
            val controller = controller(
                capture,
                transport,
                pool,
                createCapture = {
                    factoryEntered.countDown()
                    check(allowFactoryReturn.await(3, TimeUnit.SECONDS)) {
                        "Timed out waiting to return the capture after both join windows"
                    }
                    capture
                },
                workerJoinTimeoutMillis = 50,
            )

            controller.start(CONFIG)
            assertTrue("Capture factory did not block", factoryEntered.await(3, TimeUnit.SECONDS))
            controller.requestStop(SenderStopReason.USER_REQUEST)
            try {
                assertTrue(
                    "Cleanup could not close transport while capture factory was blocked",
                    transport.closeEntered.await(1, TimeUnit.SECONDS),
                )
                assertNull(runBlocking { controller.awaitTermination(200) })
                assertEquals(SenderState.STOPPING, controller.snapshot.state)
                assertEquals("Pool reset before capture factory exit", 1L, pool.metrics().contentionDroppedFrames)
            } finally {
                allowFactoryReturn.countDown()
            }

            val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })
            assertEquals(SenderState.STOPPED, terminal.state)
            assertEquals(0, capture.startCalls.get())
            assertEquals(1, capture.stopCalls.get())
            assertEquals(1, capture.closeCalls.get())
            assertEquals(1, transport.closeCalls.get())
            assertEquals(4, pool.metrics().freeSlots)
        }

    @Test(timeout = 10_000)
    fun projectionRevocationRemainsStoppedWhenCaptureFactoryThrowsAfterBothJoinWindows() =
        withController {
            val factoryEntered = CountDownLatch(1)
            val allowFactoryThrow = CountDownLatch(1)
            val failure = CaptureException("late capture factory failure after both join windows")
            val pool = poolWithResetMarker()
            val unusedCapture = ScriptedCapture(emptyList())
            val transport = FakeTransport()
            val controller = controller(
                unusedCapture,
                transport,
                pool,
                createCapture = {
                    factoryEntered.countDown()
                    check(allowFactoryThrow.await(3, TimeUnit.SECONDS)) {
                        "Timed out waiting to throw after both join windows"
                    }
                    throw failure
                },
                workerJoinTimeoutMillis = 50,
            )

            controller.start(CONFIG)
            assertTrue("Capture factory did not block", factoryEntered.await(3, TimeUnit.SECONDS))
            controller.requestStop(SenderStopReason.PROJECTION_REVOKED)
            try {
                assertTrue(
                    "Cleanup could not close transport while capture factory was blocked",
                    transport.closeEntered.await(1, TimeUnit.SECONDS),
                )
                assertNull(runBlocking { controller.awaitTermination(200) })
                assertEquals(SenderState.STOPPING, controller.snapshot.state)
                assertEquals("Pool reset before capture factory exit", 1L, pool.metrics().contentionDroppedFrames)
            } finally {
                allowFactoryThrow.countDown()
            }

            val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })
            assertEquals(SenderState.STOPPED, terminal.state)
            assertEquals(1, transport.closeCalls.get())
            assertEquals(0, unusedCapture.startCalls.get())
            assertEquals(0, unusedCapture.stopCalls.get())
            assertEquals(0, unusedCapture.closeCalls.get())
            assertEquals(4, pool.metrics().freeSlots)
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
    fun captureRejectsAReadThatIsNotFrameAligned() {
        assertInvalidCaptureRead(2)
    }

    @Test(timeout = 10_000)
    fun captureRejectsANegativeRead() {
        assertInvalidCaptureRead(-4)
    }

    @Test(timeout = 10_000)
    fun captureRejectsAReadLargerThanTheRequestedBufferRegion() {
        assertInvalidCaptureRead(3_844)
    }

    @Test(timeout = 10_000)
    fun captureReadSelfCancellationIsATerminalFailure() = withController {
        val failure = CancellationException("capture canceled itself")
        val capture = ScriptedCapture(emptyList(), readFailure = failure)
        val transport = FakeTransport()
        val controller = controller(capture, transport)

        controller.start(CONFIG)
        val observed = runBlocking { controller.awaitTermination(500) }
        if (observed == null) {
            controller.requestStop(SenderStopReason.USER_REQUEST)
            runBlocking { controller.awaitTermination(3_000) }
        }

        assertNotNull("Self-cancellation was swallowed", observed)
        val terminal = requireNotNull(observed)
        assertEquals(SenderState.FAILED, terminal.state)
        assertEquals(SenderFailureCategory.UNEXPECTED_INTERNAL, terminal.failureCategory)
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
        assertEquals(1L, terminal.metrics.capturedFrames)
        assertEquals(0L, terminal.metrics.sentFrames)
        assertEquals(1L, terminal.metrics.droppedFrames)
        assertReleasedExactlyOnce(capture, transport)
    }

    @Test(timeout = 10_000)
    fun sendSelfCancellationIsATerminalFailure() = withController {
        val failure = CancellationException("send canceled itself")
        val capture = ScriptedCapture(listOf(patternedFrame(22)))
        val transport = FakeTransport(sendFailure = failure)
        val controller = controller(capture, transport)

        controller.start(CONFIG)
        val observed = runBlocking { controller.awaitTermination(500) }
        if (observed == null) {
            controller.requestStop(SenderStopReason.USER_REQUEST)
            runBlocking { controller.awaitTermination(3_000) }
        }

        assertNotNull("Self-cancellation was swallowed", observed)
        val terminal = requireNotNull(observed)
        assertEquals(SenderState.FAILED, terminal.state)
        assertEquals(SenderFailureCategory.UNEXPECTED_INTERNAL, terminal.failureCategory)
        assertSame(failure, terminal.failureCause)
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
    fun nonresponsiveHandshakeDefersResetAndTerminationUntilLifecycleActuallyExits() = withController {
        val pool = poolWithResetMarker()
        val capture = ScriptedCapture(emptyList())
        val transport = NonresponsiveHandshakeTransport()
        val controller = controller(
            capture,
            transport,
            pool,
            workerJoinTimeoutMillis = 50,
        )

        controller.start(CONFIG)
        assertTrue("Lifecycle did not enter handshake", transport.connectEntered.await(3, TimeUnit.SECONDS))
        controller.requestStop(SenderStopReason.USER_REQUEST)
        assertTrue("Cleanup did not close capture", capture.closeEntered.await(3, TimeUnit.SECONDS))
        try {
            assertNull(runBlocking { controller.awaitTermination(200) })
            assertEquals(SenderState.STOPPING, controller.snapshot.state)
            assertEquals("Pool reset before lifecycle exit", 1L, pool.metrics().contentionDroppedFrames)
        } finally {
            transport.allowConnectReturn.countDown()
        }

        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })
        assertEquals(SenderState.FAILED, terminal.state)
        assertEquals(1, transport.closeCalls.get())
        assertEquals(1, capture.stopCalls.get())
        assertEquals(1, capture.closeCalls.get())
        assertEquals(4, pool.metrics().freeSlots)
    }

    @Test(timeout = 10_000)
    fun nonresponsiveCaptureStartDefersResetAndTerminationUntilLifecycleActuallyExits() = withController {
        val pool = poolWithResetMarker()
        val capture = NonresponsiveCaptureStart()
        val transport = FakeTransport()
        val controller = controller(
            capture,
            transport,
            pool,
            workerJoinTimeoutMillis = 50,
        )

        controller.start(CONFIG)
        assertTrue("Lifecycle did not enter capture start", capture.startEntered.await(3, TimeUnit.SECONDS))
        controller.requestStop(SenderStopReason.USER_REQUEST)
        assertTrue("Cleanup did not close capture", capture.closeEntered.await(3, TimeUnit.SECONDS))
        try {
            assertNull(runBlocking { controller.awaitTermination(200) })
            assertEquals(SenderState.STOPPING, controller.snapshot.state)
            assertEquals("Pool reset before lifecycle exit", 1L, pool.metrics().contentionDroppedFrames)
        } finally {
            capture.allowStartReturn.countDown()
        }

        val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })
        assertEquals(SenderState.FAILED, terminal.state)
        assertEquals(1, transport.closeCalls.get())
        assertEquals(1, capture.stopCalls.get())
        assertEquals(1, capture.closeCalls.get())
        assertEquals(4, pool.metrics().freeSlots)
    }

    @Test(timeout = 10_000)
    fun dedicatedCleanupDispatcherUnblocksHandshakeWhenCaptureLaneIsOccupied() {
        val controlExecutor = Executors.newSingleThreadExecutor()
        val captureExecutor = Executors.newSingleThreadExecutor()
        val senderExecutor = Executors.newSingleThreadExecutor()
        val cleanupExecutor = Executors.newSingleThreadExecutor()
        val controlDispatcher = controlExecutor.asCoroutineDispatcher()
        val captureDispatcher = captureExecutor.asCoroutineDispatcher()
        val senderDispatcher = senderExecutor.asCoroutineDispatcher()
        val cleanupDispatcher = cleanupExecutor.asCoroutineDispatcher()
        val capture = ScriptedCapture(emptyList())
        val transport = FakeTransport(blockNegotiation = true)
        val controller = SenderController(
            SenderDependencies(
                createTransport = { transport },
                createCapture = { capture },
                controlDispatcher = controlDispatcher,
                captureDispatcher = captureDispatcher,
                senderDispatcher = senderDispatcher,
                cleanupDispatcher = cleanupDispatcher,
                workerJoinTimeoutMillis = 500,
                readyPollTimeoutMillis = 5,
            ),
        )

        try {
            controller.start(CONFIG)
            assertTrue("Handshake did not occupy the capture/setup lane", transport.connectEntered.await(3, TimeUnit.SECONDS))
            controller.requestStop(SenderStopReason.USER_REQUEST)
            val terminal = requireNotNull(runBlocking { controller.awaitTermination(3_000) })

            assertEquals(SenderState.STOPPED, terminal.state)
            assertReleasedExactlyOnce(capture, transport)
        } finally {
            controlDispatcher.close()
            captureDispatcher.close()
            senderDispatcher.close()
            cleanupDispatcher.close()
            controlExecutor.shutdownNow()
            captureExecutor.shutdownNow()
            senderExecutor.shutdownNow()
            cleanupExecutor.shutdownNow()
            assertTrue(controlExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(captureExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(senderExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(cleanupExecutor.awaitTermination(2, TimeUnit.SECONDS))
        }
    }

    @Test(timeout = 10_000)
    fun singleLaneCaptureWorkCannotStarveSendingAfterACompleteFrameIsPublished() {
        val controlExecutor = Executors.newSingleThreadExecutor()
        val captureExecutor = Executors.newSingleThreadExecutor()
        val senderExecutor = Executors.newSingleThreadExecutor()
        val cleanupExecutor = Executors.newSingleThreadExecutor()
        val controlDispatcher = controlExecutor.asCoroutineDispatcher()
        val captureDispatcher = captureExecutor.asCoroutineDispatcher()
        val senderDispatcher = senderExecutor.asCoroutineDispatcher()
        val cleanupDispatcher = cleanupExecutor.asCoroutineDispatcher()
        val capture = ScriptedCapture(listOf(patternedFrame(63)))
        val transport = FakeTransport(expectedSends = 1)
        val controller = SenderController(
            SenderDependencies(
                createTransport = { transport },
                createCapture = { capture },
                controlDispatcher = controlDispatcher,
                captureDispatcher = captureDispatcher,
                senderDispatcher = senderDispatcher,
                cleanupDispatcher = cleanupDispatcher,
                readyPollTimeoutMillis = 5,
            ),
        )
        var streamed = false

        try {
            controller.start(CONFIG)
            streamed = transport.sent.await(1, TimeUnit.SECONDS)
        } finally {
            controller.requestStop(SenderStopReason.USER_REQUEST)
            requireNotNull(runBlocking { controller.awaitTermination(3_000) })
            controlDispatcher.close()
            captureDispatcher.close()
            senderDispatcher.close()
            cleanupDispatcher.close()
            controlExecutor.shutdownNow()
            captureExecutor.shutdownNow()
            senderExecutor.shutdownNow()
            cleanupExecutor.shutdownNow()
            assertTrue(controlExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(captureExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(senderExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(cleanupExecutor.awaitTermination(2, TimeUnit.SECONDS))
        }

        assertTrue("Sender was starved behind a blocking capture read", streamed)
        assertArrayEquals(patternedFrame(63), transport.frames.single())
        assertReleasedExactlyOnce(capture, transport)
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
            val captureExecutor = Executors.newSingleThreadExecutor()
            val senderExecutor = Executors.newSingleThreadExecutor()
            val cleanupExecutor = Executors.newSingleThreadExecutor()
            val captureDispatcher = captureExecutor.asCoroutineDispatcher()
            val senderDispatcher = senderExecutor.asCoroutineDispatcher()
            val cleanupDispatcher = cleanupExecutor.asCoroutineDispatcher()
            try {
                val controller = SenderController(
                    SenderDependencies(
                        createTransport = { error("Transport must not be created after immediate stop") },
                        createCapture = { error("Capture must not be created after immediate stop") },
                        controlDispatcher = controlDispatcher,
                        captureDispatcher = captureDispatcher,
                        senderDispatcher = senderDispatcher,
                        cleanupDispatcher = cleanupDispatcher,
                    ),
                )

                controller.start(CONFIG)
                assertTrue(controlDispatcher.firstDispatch.await(1, TimeUnit.SECONDS))
                controller.requestStop(SenderStopReason.USER_REQUEST)
                controlDispatcher.releaseFirst()

                val terminal = requireNotNull(runBlocking { controller.awaitTermination(1_000) })
                assertEquals(SenderState.STOPPED, terminal.state)
            } finally {
                captureDispatcher.close()
                senderDispatcher.close()
                cleanupDispatcher.close()
                captureExecutor.shutdownNow()
                senderExecutor.shutdownNow()
                cleanupExecutor.shutdownNow()
                assertTrue(captureExecutor.awaitTermination(2, TimeUnit.SECONDS))
                assertTrue(senderExecutor.awaitTermination(2, TimeUnit.SECONDS))
                assertTrue(cleanupExecutor.awaitTermination(2, TimeUnit.SECONDS))
            }
        }
    }

    @Test(timeout = 10_000)
    fun concurrentStopCannotEnterCleanupBeforeStartIsPublishedAndAdmitted() = withController {
        val lifecycleAdmitted = CountDownLatch(1)
        val allowStartToReturn = CountDownLatch(1)
        val capture = ScriptedCapture(emptyList())
        val transport = FakeTransport()
        val controller = controllerWithLifecycleAdmissionHook(capture, transport) {
            lifecycleAdmitted.countDown()
            check(allowStartToReturn.await(3, TimeUnit.SECONDS)) {
                "Timed out waiting to return from start admission"
            }
        }
        val startExecutor = Executors.newSingleThreadExecutor()
        val startFuture = startExecutor.submit { controller.start(CONFIG) }

        val observed = try {
            assertTrue("Start did not reach the admission gate", lifecycleAdmitted.await(1, TimeUnit.SECONDS))
            controller.requestStop(SenderStopReason.USER_REQUEST)
            runBlocking { controller.awaitTermination(1_000) }
        } finally {
            allowStartToReturn.countDown()
            startFuture.get(2, TimeUnit.SECONDS)
            startExecutor.shutdownNow()
            assertTrue(startExecutor.awaitTermination(2, TimeUnit.SECONDS))
        }

        assertNotNull("Accepted stop was lost while the lifecycle was admitted", observed)
        assertEquals(SenderState.STOPPED, requireNotNull(observed).state)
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
        private val captureExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "sender-controller-capture-unit").apply { isDaemon = false }
        }
        private val senderExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "sender-controller-sender-unit").apply { isDaemon = false }
        }
        private val cleanupExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "sender-controller-cleanup-unit").apply { isDaemon = false }
        }
        private val controlDispatcher: ExecutorCoroutineDispatcher = controlExecutor.asCoroutineDispatcher()
        private val captureDispatcher: ExecutorCoroutineDispatcher = captureExecutor.asCoroutineDispatcher()
        private val senderDispatcher: ExecutorCoroutineDispatcher = senderExecutor.asCoroutineDispatcher()
        private val cleanupDispatcher: ExecutorCoroutineDispatcher = cleanupExecutor.asCoroutineDispatcher()

        private fun dependencies(
            capture: PlaybackCaptureSource,
            transport: SenderTransport,
            pool: PcmFramePool = PcmFramePool(),
            createCapture: () -> PlaybackCaptureSource = { capture },
            workerJoinTimeoutMillis: Long = 1_000,
            awaitMetricsPublication: suspend () -> Unit = { kotlinx.coroutines.delay(250) },
        ): SenderDependencies =
            SenderDependencies(
                createTransport = { transport },
                createCapture = createCapture,
                controlDispatcher = controlDispatcher,
                captureDispatcher = captureDispatcher,
                senderDispatcher = senderDispatcher,
                cleanupDispatcher = cleanupDispatcher,
                framePool = pool,
                workerJoinTimeoutMillis = workerJoinTimeoutMillis,
                readyPollTimeoutMillis = 5,
                awaitMetricsPublication = awaitMetricsPublication,
            )

        fun controller(
            capture: PlaybackCaptureSource,
            transport: SenderTransport,
            pool: PcmFramePool = PcmFramePool(),
            createCapture: () -> PlaybackCaptureSource = { capture },
            workerJoinTimeoutMillis: Long = 1_000,
            awaitMetricsPublication: suspend () -> Unit = { kotlinx.coroutines.delay(250) },
        ): SenderController = SenderController(
            dependencies(
                capture,
                transport,
                pool,
                createCapture,
                workerJoinTimeoutMillis,
                awaitMetricsPublication,
            ),
        )

        fun controllerWithLifecycleAdmissionHook(
            capture: PlaybackCaptureSource,
            transport: SenderTransport,
            beforeLifecycleStart: () -> Unit,
        ): SenderController = SenderController.withLifecycleAdmissionHook(
            dependencies(capture, transport),
            beforeLifecycleStart,
        )

        override fun close() {
            controlDispatcher.close()
            captureDispatcher.close()
            senderDispatcher.close()
            cleanupDispatcher.close()
            controlExecutor.shutdownNow()
            captureExecutor.shutdownNow()
            senderExecutor.shutdownNow()
            cleanupExecutor.shutdownNow()
            assertTrue(controlExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(captureExecutor.awaitTermination(2, TimeUnit.SECONDS))
            assertTrue(senderExecutor.awaitTermination(2, TimeUnit.SECONDS))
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

    private class InvalidReadCapture(
        private val result: Int,
    ) : PlaybackCaptureSource {
        val readCalls = AtomicInteger()
        val startCalls = AtomicInteger()
        val stopCalls = AtomicInteger()
        val closeCalls = AtomicInteger()

        override fun start() {
            startCalls.incrementAndGet()
        }

        override fun read(destination: ByteArray, offset: Int, length: Int): Int {
            check(readCalls.incrementAndGet() == 1) { "Invalid read result was not rejected immediately" }
            return result
        }

        override fun stop() {
            stopCalls.incrementAndGet()
        }

        override fun close() {
            closeCalls.incrementAndGet()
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
        val closeEntered = CountDownLatch(1)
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
            closeEntered.countDown()
            closed.countDown()
            closeFailure?.let { throw it }
        }
    }

    private class ReleasableFirstSendTransport : SenderTransport {
        val sendEntered = CountDownLatch(1)
        val allowFirstSend = CountDownLatch(1)
        val sent = CountDownLatch(1)
        private val closed = CountDownLatch(1)
        private val firstSend = AtomicBoolean(true)

        override fun connectAndNegotiate() = Unit

        override fun sendPcm(pcmBytes: ByteArray, length: Int) {
            assertEquals(3_840, length)
            if (firstSend.compareAndSet(true, false)) {
                sendEntered.countDown()
                while (!allowFirstSend.await(100, TimeUnit.MILLISECONDS)) {
                    if (closed.count == 0L) return
                }
            }
            sent.countDown()
        }

        override fun close() {
            closed.countDown()
            allowFirstSend.countDown()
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

    private class NonresponsiveHandshakeTransport : SenderTransport {
        val connectEntered = CountDownLatch(1)
        val allowConnectReturn = CountDownLatch(1)
        val closeCalls = AtomicInteger()

        override fun connectAndNegotiate() {
            connectEntered.countDown()
            check(allowConnectReturn.await(3, TimeUnit.SECONDS)) { "Timed out waiting to finish handshake" }
        }

        override fun sendPcm(pcmBytes: ByteArray, length: Int) = error("Send must not start")

        override fun close() {
            closeCalls.incrementAndGet()
        }
    }

    private class NonresponsiveCaptureStart : PlaybackCaptureSource {
        val startEntered = CountDownLatch(1)
        val allowStartReturn = CountDownLatch(1)
        val closeEntered = CountDownLatch(1)
        val stopCalls = AtomicInteger()
        val closeCalls = AtomicInteger()

        override fun start() {
            startEntered.countDown()
            check(allowStartReturn.await(3, TimeUnit.SECONDS)) { "Timed out waiting to finish capture start" }
        }

        override fun read(destination: ByteArray, offset: Int, length: Int): Int = error("Read must not start")

        override fun stop() {
            stopCalls.incrementAndGet()
        }

        override fun close() {
            closeCalls.incrementAndGet()
            closeEntered.countDown()
        }
    }

    private class FirstDispatchGate : ExecutorCoroutineDispatcher() {
        private val first = AtomicBoolean(true)
        private val held = AtomicReference<Runnable?>()
        override val executor = Executors.newSingleThreadExecutor { runnable ->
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

        private fun <T> withController(block: ControllerFixture.() -> T): T =
            ControllerFixture().use(block)

        private fun patternedFrame(id: Int): ByteArray =
            ByteArray(3_840) { index -> ((id ushr ((index and 3) * 8)) and 0xFF).toByte() }

        private fun poolWithResetMarker(): PcmFramePool =
            PcmFramePool().also { pool ->
                val captureOwned = List(PcmFramePool.CAPACITY_SLOTS) {
                    requireNotNull(pool.acquireForCapture())
                }
                assertNull(pool.acquireForCapture())
                captureOwned.forEach(pool::releaseFromCapture)
            }

        private fun assertInvalidCaptureRead(result: Int) {
            withController {
                val capture = InvalidReadCapture(result)
                val transport = FakeTransport()
                val controller = controller(capture, transport)

                controller.start(CONFIG)
                val observed = runBlocking { controller.awaitTermination(500) }
                if (observed == null) {
                    controller.requestStop(SenderStopReason.USER_REQUEST)
                    runBlocking { controller.awaitTermination(3_000) }
                }

                assertNotNull("Invalid read $result did not terminate capture", observed)
                val terminal = requireNotNull(observed)
                assertEquals(SenderState.FAILED, terminal.state)
                assertEquals(SenderFailureCategory.CAPTURE_CAPABILITY, terminal.failureCategory)
                assertTrue(terminal.failureCause is CaptureException)
                assertEquals(1, capture.readCalls.get())
                assertEquals(0, transport.frames.size)
                assertEquals(1, transport.closeCalls.get())
                assertEquals(1, capture.stopCalls.get())
                assertEquals(1, capture.closeCalls.get())
            }
        }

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
