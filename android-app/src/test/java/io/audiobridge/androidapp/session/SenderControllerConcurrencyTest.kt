package io.audiobridge.androidapp.session

import io.audiobridge.androidapp.buffer.PcmFramePool
import io.audiobridge.androidapp.capture.CaptureException
import io.audiobridge.androidapp.capture.PlaybackCaptureSource
import io.audiobridge.androidapp.network.SenderTransport
import io.audiobridge.androidapp.network.TransportConfig
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderControllerConcurrencyTest {
    @Test(timeout = 30_000)
    fun moreThanOneHundredThousandPatternedFramesStayWholeAndWorkersTerminate() {
        val controlPrefix = "sender-controller-control-concurrency"
        val capturePrefix = "sender-controller-capture-concurrency"
        val senderPrefix = "sender-controller-sender-concurrency"
        val cleanupPrefix = "sender-controller-cleanup-concurrency"
        val controlExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, controlPrefix).apply { isDaemon = false }
        }
        val threadIndex = AtomicInteger()
        val captureExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "$capturePrefix-${threadIndex.incrementAndGet()}").apply { isDaemon = false }
        }
        val senderExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "$senderPrefix-${threadIndex.incrementAndGet()}").apply { isDaemon = false }
        }
        val cleanupExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, cleanupPrefix).apply { isDaemon = false }
        }
        val controlDispatcher = controlExecutor.asCoroutineDispatcher()
        val captureDispatcher = captureExecutor.asCoroutineDispatcher()
        val senderDispatcher = senderExecutor.asCoroutineDispatcher()
        val cleanupDispatcher = cleanupExecutor.asCoroutineDispatcher()
        val capture = PatternCapture(FRAME_COUNT)
        val transport = ValidatingTransport()
        val pool = PcmFramePool()
        val controller = SenderController(
            SenderDependencies(
                createTransport = { transport },
                createCapture = { capture },
                controlDispatcher = controlDispatcher,
                captureDispatcher = captureDispatcher,
                senderDispatcher = senderDispatcher,
                cleanupDispatcher = cleanupDispatcher,
                framePool = pool,
                workerJoinTimeoutMillis = 2_000,
                readyPollTimeoutMillis = 1,
            ),
        )

        try {
            controller.start(TransportConfig("receiver.test", 42_000))
            assertTrue("Capture did not generate $FRAME_COUNT frames", capture.generated.await(20, TimeUnit.SECONDS))
            controller.requestStop(SenderStopReason.USER_REQUEST)
            val terminal = requireNotNull(runBlocking { controller.awaitTermination(5_000) })

            assertEquals(SenderState.STOPPED, terminal.state)
            assertNull(transport.failure.get())
            assertEquals(FRAME_COUNT.toLong(), terminal.metrics.capturedFrames)
            assertEquals(FRAME_COUNT.toLong() * PCM_BYTES, terminal.metrics.capturedBytes)
            assertEquals(transport.sentFrames.get().toLong(), terminal.metrics.sentFrames)
            assertEquals(terminal.metrics.sentFrames * PCM_BYTES, terminal.metrics.sentBytes)
            assertEquals(terminal.metrics.droppedFrames * PCM_BYTES, terminal.metrics.droppedBytes)
            assertEquals(
                "Every published frame must be sent or explicitly dropped",
                terminal.metrics.capturedFrames,
                terminal.metrics.sentFrames + terminal.metrics.droppedFrames,
            )
            assertEquals(4, pool.metrics().freeSlots)
            assertEquals(0, pool.metrics().readySlots)
            assertEquals(1, transport.closeCalls.get())
            assertEquals(1, capture.stopCalls.get())
            assertEquals(1, capture.closeCalls.get())
        } finally {
            controlDispatcher.close()
            captureDispatcher.close()
            senderDispatcher.close()
            cleanupDispatcher.close()
            controlExecutor.shutdown()
            captureExecutor.shutdown()
            senderExecutor.shutdown()
            cleanupExecutor.shutdown()
            val controlStoppedGracefully = controlExecutor.awaitTermination(2, TimeUnit.SECONDS)
            val captureStoppedGracefully = captureExecutor.awaitTermination(2, TimeUnit.SECONDS)
            val senderStoppedGracefully = senderExecutor.awaitTermination(2, TimeUnit.SECONDS)
            val cleanupStoppedGracefully = cleanupExecutor.awaitTermination(2, TimeUnit.SECONDS)
            if (!controlStoppedGracefully) controlExecutor.shutdownNow()
            if (!captureStoppedGracefully) captureExecutor.shutdownNow()
            if (!senderStoppedGracefully) senderExecutor.shutdownNow()
            if (!cleanupStoppedGracefully) cleanupExecutor.shutdownNow()
            assertTrue("Control dispatcher required forced shutdown", controlStoppedGracefully)
            assertTrue("Capture dispatcher required forced shutdown", captureStoppedGracefully)
            assertTrue("Sender dispatcher required forced shutdown", senderStoppedGracefully)
            assertTrue("Cleanup dispatcher required forced shutdown", cleanupStoppedGracefully)
        }

        val leaked = Thread.getAllStackTraces().keys.filter { thread ->
            thread.isAlive && (
                thread.name.startsWith(controlPrefix) ||
                    thread.name.startsWith(capturePrefix) ||
                    thread.name.startsWith(senderPrefix) ||
                    thread.name.startsWith(cleanupPrefix)
                )
        }
        assertTrue("Named controller workers leaked: ${leaked.map(Thread::getName)}", leaked.isEmpty())
    }

    private class PatternCapture(private val frameCount: Int) : PlaybackCaptureSource {
        val generated = CountDownLatch(1)
        val stopCalls = AtomicInteger()
        val closeCalls = AtomicInteger()
        private val stopped = CountDownLatch(1)
        private var nextId = 0

        override fun start() = Unit

        override fun read(destination: ByteArray, offset: Int, length: Int): Int {
            if (nextId >= frameCount) {
                generated.countDown()
                stopped.await()
                throw CaptureException("stopped")
            }
            assertEquals(0, offset)
            assertEquals(3_840, length)
            val id = nextId++ xor PATTERN_MASK
            val b0 = id.toByte()
            val b1 = (id ushr 8).toByte()
            val b2 = (id ushr 16).toByte()
            val b3 = (id ushr 24).toByte()
            var index = 0
            while (index < destination.size) {
                destination[index] = b0
                destination[index + 1] = b1
                destination[index + 2] = b2
                destination[index + 3] = b3
                index += 4
            }
            return destination.size
        }

        override fun stop() {
            stopCalls.incrementAndGet()
            stopped.countDown()
        }

        override fun close() {
            closeCalls.incrementAndGet()
            stopped.countDown()
        }
    }

    private class ValidatingTransport : SenderTransport {
        val sentFrames = AtomicInteger()
        val closeCalls = AtomicInteger()
        val failure = AtomicReference<Throwable?>()
        private var lastId = -1

        override fun connectAndNegotiate() = Unit

        override fun sendPcm(pcmBytes: ByteArray, length: Int) {
            try {
                check(length == 3_840) { "Partial frame length: $length" }
                check(pcmBytes.size == 3_840) { "Unexpected frame storage: ${pcmBytes.size}" }
                val word = (pcmBytes[0].toInt() and 0xFF) or
                    ((pcmBytes[1].toInt() and 0xFF) shl 8) or
                    ((pcmBytes[2].toInt() and 0xFF) shl 16) or
                    ((pcmBytes[3].toInt() and 0xFF) shl 24)
                val id = word xor PATTERN_MASK
                check(id > lastId) { "Frame order moved backward: previous=$lastId current=$id" }
                var index = 0
                while (index < length) {
                    check(pcmBytes[index] == pcmBytes[0]) { "Torn byte at $index for frame $id" }
                    check(pcmBytes[index + 1] == pcmBytes[1]) { "Torn byte at ${index + 1} for frame $id" }
                    check(pcmBytes[index + 2] == pcmBytes[2]) { "Torn byte at ${index + 2} for frame $id" }
                    check(pcmBytes[index + 3] == pcmBytes[3]) { "Torn byte at ${index + 3} for frame $id" }
                    index += 4
                }
                lastId = id
                sentFrames.incrementAndGet()
            } catch (problem: Throwable) {
                failure.compareAndSet(null, problem)
                throw problem
            }
        }

        override fun close() {
            closeCalls.incrementAndGet()
        }
    }

    companion object {
        private const val FRAME_COUNT = 100_001
        private const val PCM_BYTES = 3_840L
        private const val PATTERN_MASK = 0x5A5A5A5A
    }
}
