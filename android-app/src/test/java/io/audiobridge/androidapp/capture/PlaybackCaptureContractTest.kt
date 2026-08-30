package io.audiobridge.androidapp.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PlaybackCaptureContractTest {
    @Test
    fun startStartsAnInitializedRecordExactlyOnce() {
        val record = FakeAudioRecord()
        val source = AndroidPlaybackCaptureSource(record)

        source.start()

        assertEquals(1, record.startCalls)
        assertThrows(CaptureException::class.java) { source.start() }
        assertEquals(1, record.startCalls)
    }

    @Test
    fun startRejectsAnUninitializedRecord() {
        val record = FakeAudioRecord(initialized = false)
        val source = AndroidPlaybackCaptureSource(record)

        assertThrows(CaptureException::class.java) { source.start() }

        assertEquals(0, record.startCalls)
    }

    @Test
    fun failedStartConsumesTheSingleStartAttemptUntilClose() {
        val startFailure = IllegalStateException("start failed")
        val record = FakeAudioRecord(startFailure = startFailure)
        val source = AndroidPlaybackCaptureSource(record)

        val thrown = assertThrows(CaptureException::class.java) { source.start() }

        assertTrue(thrown.cause === startFailure)
        assertThrows(CaptureException::class.java) { source.start() }
        assertEquals(1, record.startCalls)
        source.close()
        assertEquals(1, record.releaseCalls)
    }

    @Test
    fun readRequiresStartedSource() {
        val source = AndroidPlaybackCaptureSource(FakeAudioRecord())

        assertThrows(CaptureException::class.java) { source.read(ByteArray(4), 0, 4) }
    }

    @Test
    fun readRejectsOutOfBoundsAndMisalignedArgumentsBeforeCallingRecord() {
        val record = FakeAudioRecord()
        val source = AndroidPlaybackCaptureSource(record)
        source.start()

        assertThrows(IllegalArgumentException::class.java) { source.read(ByteArray(4), -1, 4) }
        assertThrows(IllegalArgumentException::class.java) { source.read(ByteArray(4), 2, 4) }
        assertThrows(IllegalArgumentException::class.java) { source.read(ByteArray(8), 0, 6) }

        assertEquals(0, record.readCalls)
    }

    @Test
    fun readReturnsZeroAndAlignedShortReads() {
        val record = FakeAudioRecord(readResults = ArrayDeque(listOf(0, 4)))
        val source = AndroidPlaybackCaptureSource(record)
        source.start()

        assertEquals(0, source.read(ByteArray(8), 0, 8))
        assertEquals(4, source.read(ByteArray(8), 4, 4))
        assertEquals(listOf(0 to 8, 4 to 4), record.readArguments)
    }

    @Test
    fun readTranslatesFrameworkErrorCodes() {
        val record = FakeAudioRecord(readResults = ArrayDeque(listOf(-6, -3)))
        val source = AndroidPlaybackCaptureSource(record)
        source.start()

        assertThrows(CaptureException::class.java) { source.read(ByteArray(4), 0, 4) }
        assertThrows(CaptureException::class.java) { source.read(ByteArray(4), 0, 4) }
    }

    @Test
    fun readRejectsMisalignedPositiveFrameworkResult() {
        val record = FakeAudioRecord(readResults = ArrayDeque(listOf(2)))
        val source = AndroidPlaybackCaptureSource(record)
        source.start()

        assertThrows(CaptureException::class.java) { source.read(ByteArray(4), 0, 4) }
    }

    @Test
    fun stopIsIdempotentBeforeAndAfterStart() {
        val record = FakeAudioRecord()
        val source = AndroidPlaybackCaptureSource(record)

        source.stop()
        source.stop()
        assertEquals(0, record.stopCalls)

        source.start()
        source.stop()
        source.stop()
        assertEquals(1, record.stopCalls)
        assertThrows(CaptureException::class.java) { source.read(ByteArray(4), 0, 4) }
    }

    @Test
    fun closeReleasesExactlyOnceAndIsIdempotent() {
        val record = FakeAudioRecord()
        val source = AndroidPlaybackCaptureSource(record)
        source.start()

        source.close()
        source.close()

        assertEquals(1, record.stopCalls)
        assertEquals(1, record.releaseCalls)
        assertThrows(CaptureException::class.java) { source.start() }
    }

    @Test
    fun closeBeforeStartReleasesAndPreventsFutureStart() {
        val record = FakeAudioRecord()
        val source = AndroidPlaybackCaptureSource(record)

        source.close()
        source.close()

        assertEquals(0, record.stopCalls)
        assertEquals(1, record.releaseCalls)
        assertThrows(CaptureException::class.java) { source.start() }
    }

    @Test
    fun closeRetainsStopFailureAndSuppressesReleaseFailure() {
        val stopFailure = IllegalStateException("stop failed")
        val releaseFailure = IllegalStateException("release failed")
        val record = FakeAudioRecord(stopFailure = stopFailure, releaseFailure = releaseFailure)
        val source = AndroidPlaybackCaptureSource(record)
        source.start()

        val thrown = assertThrows(CaptureException::class.java) { source.close() }

        assertTrue(thrown.cause === stopFailure)
        assertEquals(1, thrown.suppressed.size)
        assertTrue(thrown.suppressed.single().cause === releaseFailure)
        assertEquals(1, record.stopCalls)
        assertEquals(1, record.releaseCalls)
        source.close()
        assertEquals(1, record.stopCalls)
        assertEquals(1, record.releaseCalls)
    }

    @Test(timeout = 5_000)
    fun stopCanProgressAndUnblockAnInFlightRead() {
        val record = BlockingAudioRecord(unblockReadOnStop = true)
        val source = AndroidPlaybackCaptureSource(record)
        val executor = Executors.newFixedThreadPool(2)
        source.start()

        try {
            val read = executor.submit<Int> { source.read(ByteArray(4), 0, 4) }
            assertTrue("Read did not enter the blocking facade", record.readEntered.await(1, TimeUnit.SECONDS))

            val stop = executor.submit { source.stop() }

            assertTrue("Stop could not progress while read was blocked", record.stopCalled.await(1, TimeUnit.SECONDS))
            stop.get(1, TimeUnit.SECONDS)
            assertEquals(4, read.get(1, TimeUnit.SECONDS))
            assertEquals(1, record.stopCalls.get())
        } finally {
            record.allowReadReturn.countDown()
            executor.shutdownNow()
            source.close()
        }
    }

    @Test(timeout = 5_000)
    fun closeWaitsForInFlightReadBeforeReleasingExactlyOnce() {
        val record = BlockingAudioRecord(unblockReadOnStop = false)
        val source = AndroidPlaybackCaptureSource(record)
        val executor = Executors.newFixedThreadPool(2)
        source.start()

        try {
            val read = executor.submit<Int> { source.read(ByteArray(4), 0, 4) }
            assertTrue("Read did not enter the blocking facade", record.readEntered.await(1, TimeUnit.SECONDS))

            val close = executor.submit { source.close() }

            assertTrue("Close did not attempt stop while read was blocked", record.stopCalled.await(1, TimeUnit.SECONDS))
            assertFalse("Close returned before the in-flight read exited", close.isDone)
            assertEquals(0, record.releaseCalls.get())

            record.allowReadReturn.countDown()
            assertEquals(4, read.get(1, TimeUnit.SECONDS))
            close.get(1, TimeUnit.SECONDS)
            source.close()
            assertEquals(1, record.stopCalls.get())
            assertEquals(1, record.releaseCalls.get())
        } finally {
            record.allowReadReturn.countDown()
            executor.shutdownNow()
        }
    }

    private class FakeAudioRecord(
        override val initialized: Boolean = true,
        private val readResults: ArrayDeque<Int> = ArrayDeque(listOf(4)),
        private val startFailure: RuntimeException? = null,
        private val stopFailure: RuntimeException? = null,
        private val releaseFailure: RuntimeException? = null,
    ) : AudioRecordFacade {
        var startCalls = 0
        var readCalls = 0
        var stopCalls = 0
        var releaseCalls = 0
        val readArguments = mutableListOf<Pair<Int, Int>>()

        override fun startRecording() {
            startCalls++
            startFailure?.let { throw it }
        }

        override fun readBlocking(destination: ByteArray, offset: Int, length: Int): Int {
            readCalls++
            readArguments += offset to length
            return readResults.removeFirst()
        }

        override fun stop() {
            stopCalls++
            stopFailure?.let { throw it }
        }

        override fun release() {
            releaseCalls++
            releaseFailure?.let { throw it }
        }
    }

    private class BlockingAudioRecord(
        private val unblockReadOnStop: Boolean,
    ) : AudioRecordFacade {
        override val initialized = true
        val readEntered = CountDownLatch(1)
        val stopCalled = CountDownLatch(1)
        val allowReadReturn = CountDownLatch(1)
        val stopCalls = AtomicInteger()
        val releaseCalls = AtomicInteger()

        override fun startRecording() = Unit

        override fun readBlocking(destination: ByteArray, offset: Int, length: Int): Int {
            readEntered.countDown()
            check(allowReadReturn.await(3, TimeUnit.SECONDS)) { "Timed out waiting to finish test read" }
            return 4
        }

        override fun stop() {
            stopCalls.incrementAndGet()
            stopCalled.countDown()
            if (unblockReadOnStop) allowReadReturn.countDown()
        }

        override fun release() {
            releaseCalls.incrementAndGet()
        }
    }
}
