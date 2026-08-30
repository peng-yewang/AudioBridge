package io.audiobridge.androidapp.buffer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmFramePoolTest {
    @Test
    fun exposesExactlyFourUniquePreallocatedFixedSizeSlots() {
        val pool = PcmFramePool()

        val slots = List(4) { pool.acquireForCapture()!! }

        assertEquals(4, slots.toSet().size)
        assertEquals(4, slots.map { it.pcmBytes }.toSet().size)
        assertEquals(4, slots.map { it.wireBytes }.toSet().size)
        slots.forEach { slot ->
            assertEquals(3840, slot.pcmBytes.size)
            assertEquals(3875, slot.wireBytes.size)
        }
        assertNull(pool.acquireForCapture())
        assertEquals(
            PcmFramePoolMetrics(
                capacitySlots = 4,
                freeSlots = 0,
                readySlots = 0,
                publishedFrames = 0,
                deliveredFrames = 0,
                overflowDroppedFrames = 0,
                contentionDroppedFrames = 1,
                readyHighWatermark = 0,
            ),
            pool.metrics(),
        )
    }

    @Test
    fun publishPollAndReleaseTransferTheSameSlot() {
        val pool = PcmFramePool()
        val captured = pool.acquireForCapture()!!
        captured.pcmBytes[0] = 42

        pool.publish(captured)
        val delivered = pool.pollReady(0)

        assertSame(captured, delivered)
        assertEquals(42.toByte(), delivered!!.pcmBytes[0])
        pool.releaseFromSender(delivered)
        assertEquals(4, pool.metrics().freeSlots)
        assertNull(pool.pollReady(0))
    }

    @Test
    fun incompleteCaptureCanReturnItsSlotDirectlyToTheFreeQueue() {
        val pool = PcmFramePool()
        val incomplete = pool.acquireForCapture()!!

        pool.releaseFromCapture(incomplete)

        assertEquals(4, pool.metrics().freeSlots)
        assertEquals(0, pool.metrics().readySlots)
        val reacquired = List(4) { pool.acquireForCapture()!! }
        assertTrue(reacquired.any { slot -> slot === incomplete })
    }

    @Test
    fun releaseFromCaptureRejectsForeignAndNonCaptureOwnedSlots() {
        val pool = PcmFramePool()
        val otherPool = PcmFramePool()
        val foreign = otherPool.acquireForCapture()!!
        assertThrows(IllegalArgumentException::class.java) { pool.releaseFromCapture(foreign) }
        otherPool.releaseFromCapture(foreign)

        val ready = pool.acquireForCapture()!!
        pool.publish(ready)
        assertThrows(IllegalStateException::class.java) { pool.releaseFromCapture(ready) }

        val senderOwned = pool.pollReady(0)!!
        assertThrows(IllegalStateException::class.java) { pool.releaseFromCapture(senderOwned) }
        pool.releaseFromSender(senderOwned)
        assertThrows(IllegalStateException::class.java) { pool.releaseFromCapture(senderOwned) }
    }

    @Test
    fun readyFramesRemainFifoWithoutPressure() {
        val pool = PcmFramePool()
        val slots = List(4) { pool.acquireForCapture()!! }
        slots.forEachIndexed { index, slot ->
            slot.pcmBytes[0] = index.toByte()
            pool.publish(slot)
        }

        val delivered = List(4) { pool.pollReady(0)!! }

        assertArrayEquals(byteArrayOf(0, 1, 2, 3), delivered.map { it.pcmBytes[0] }.toByteArray())
        delivered.forEach(pool::releaseFromSender)
    }

    @Test
    fun captureReclaimsTheOldestReadyFrameUnderOverflowPressure() {
        val pool = PcmFramePool()
        val slots = List(4) { pool.acquireForCapture()!! }
        slots.forEachIndexed { index, slot ->
            slot.pcmBytes[0] = index.toByte()
            pool.publish(slot)
        }

        val reclaimed = pool.acquireForCapture()!!
        assertSame(slots[0], reclaimed)
        reclaimed.pcmBytes[0] = 4
        pool.publish(reclaimed)

        val delivered = List(4) { pool.pollReady(0)!! }
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), delivered.map { it.pcmBytes[0] }.toByteArray())
        delivered.forEach(pool::releaseFromSender)
        assertEquals(
            PcmFramePoolMetrics(
                capacitySlots = 4,
                freeSlots = 4,
                readySlots = 0,
                publishedFrames = 5,
                deliveredFrames = 4,
                overflowDroppedFrames = 1,
                contentionDroppedFrames = 0,
                readyHighWatermark = 4,
            ),
            pool.metrics(),
        )
    }

    @Test
    fun captureNeverReclaimsASenderOwnedSlot() {
        val pool = PcmFramePool()
        val senderOwned = pool.acquireForCapture()!!
        pool.publish(senderOwned)
        assertSame(senderOwned, pool.pollReady(0))
        val captureOwned = List(3) { pool.acquireForCapture()!! }

        assertNull(pool.acquireForCapture())
        assertEquals(1L, pool.metrics().contentionDroppedFrames)

        captureOwned.forEach(pool::publish)
        val delivered = List(3) { pool.pollReady(0)!! }
        assertTrue(delivered.none { it === senderOwned })
        delivered.forEach(pool::releaseFromSender)
        pool.releaseFromSender(senderOwned)
    }

    @Test
    fun resetRestoresAllSlotsAndCountersAndIsIdempotent() {
        val pool = PcmFramePool()
        val originalSlots = List(4) { pool.acquireForCapture()!! }
        val originalPcmArrays = originalSlots.map { it.pcmBytes }
        val originalWireArrays = originalSlots.map { it.wireBytes }
        pool.publish(originalSlots[0])
        pool.publish(originalSlots[1])
        val senderOwned = pool.pollReady(0)!!
        assertSame(originalSlots[0], senderOwned)

        pool.reset()
        pool.reset()

        assertEquals(
            PcmFramePoolMetrics(
                capacitySlots = 4,
                freeSlots = 4,
                readySlots = 0,
                publishedFrames = 0,
                deliveredFrames = 0,
                overflowDroppedFrames = 0,
                contentionDroppedFrames = 0,
                readyHighWatermark = 0,
            ),
            pool.metrics(),
        )
        val restored = List(4) { pool.acquireForCapture()!! }
        assertEquals(4, restored.toSet().size)
        restored.forEach { slot ->
            val originalIndex = originalSlots.indexOfFirst { original -> original === slot }
            assertTrue("Reset introduced a replacement slot", originalIndex >= 0)
            assertSame(originalPcmArrays[originalIndex], slot.pcmBytes)
            assertSame(originalWireArrays[originalIndex], slot.wireBytes)
        }
    }

    @Test
    fun foreignSlotsAreRejectedBeforeOwnershipIsChanged() {
        val pool = PcmFramePool()
        val otherPool = PcmFramePool()
        val foreign = otherPool.acquireForCapture()!!

        assertThrows(IllegalArgumentException::class.java) { pool.publish(foreign) }
        assertThrows(IllegalArgumentException::class.java) { pool.releaseFromSender(foreign) }

        otherPool.publish(foreign)
        assertSame(foreign, otherPool.pollReady(0))
        otherPool.releaseFromSender(foreign)
    }

    @Test
    fun duplicateAndWrongOwnerOperationsAreRejected() {
        val pool = PcmFramePool()
        val captureOwned = pool.acquireForCapture()!!

        assertThrows(IllegalStateException::class.java) { pool.releaseFromSender(captureOwned) }
        pool.publish(captureOwned)
        assertThrows(IllegalStateException::class.java) { pool.publish(captureOwned) }

        val senderOwned = pool.pollReady(0)!!
        assertThrows(IllegalStateException::class.java) { pool.publish(senderOwned) }
        pool.releaseFromSender(senderOwned)
        assertThrows(IllegalStateException::class.java) { pool.releaseFromSender(senderOwned) }

        assertEquals(4, pool.metrics().freeSlots)
        assertEquals(0, pool.metrics().readySlots)
    }

    @Test
    fun metricsTrackPublishedDeliveredDroppedAndReadyWatermark() {
        val pool = PcmFramePool()
        val first = pool.acquireForCapture()!!
        val second = pool.acquireForCapture()!!
        pool.publish(first)
        pool.publish(second)
        val senderOwned = pool.pollReady(0)!!

        val third = pool.acquireForCapture()!!
        val fourth = pool.acquireForCapture()!!
        val reclaimed = pool.acquireForCapture()!!
        assertNull(pool.acquireForCapture())
        pool.publish(third)
        pool.publish(fourth)
        pool.publish(reclaimed)

        val snapshot = pool.metrics()
        assertEquals(5L, snapshot.publishedFrames)
        assertEquals(1L, snapshot.deliveredFrames)
        assertEquals(1L, snapshot.overflowDroppedFrames)
        assertEquals(1L, snapshot.contentionDroppedFrames)
        assertEquals(3, snapshot.readySlots)
        assertEquals(3, snapshot.readyHighWatermark)
        assertEquals(
            snapshot.publishedFrames,
            snapshot.deliveredFrames + snapshot.overflowDroppedFrames + snapshot.readySlots,
        )

        pool.releaseFromSender(senderOwned)
    }
}
