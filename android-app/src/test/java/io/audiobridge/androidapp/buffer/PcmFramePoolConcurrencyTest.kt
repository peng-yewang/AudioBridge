package io.audiobridge.androidapp.buffer

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmFramePoolConcurrencyTest {
    @Test
    fun oneHundredThousandFramesRemainWholeAlignedAndOrdered() {
        val pool = PcmFramePool()
        val start = CountDownLatch(1)
        val producerDone = AtomicBoolean()
        val executor = Executors.newFixedThreadPool(2)

        val producer = executor.submit {
            start.await()
            var published = 0
            try {
                while (published < FRAME_COUNT) {
                    val slot = pool.acquireForCapture() ?: continue
                    stamp(slot, published)
                    pool.publish(slot)
                    published++
                    if (published and 0x3FF == 0) Thread.yield()
                }
            } finally {
                producerDone.set(true)
            }
        }
        val consumer = executor.submit {
            start.await()
            var lastId = -1
            while (true) {
                val slot = pool.pollReady(2)
                if (slot == null) {
                    if (producerDone.get() && pool.metrics().readySlots == 0) break
                    continue
                }

                assertEquals(3840, slot.pcmBytes.size)
                val buffer = ByteBuffer.wrap(slot.pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
                val stampedWord = buffer.int
                val id = stampedWord xor PATTERN_MASK
                assertTrue("Frame IDs moved backward: previous=$lastId current=$id", id > lastId)
                while (buffer.remaining() >= Int.SIZE_BYTES) {
                    assertEquals("Mixed words in frame id=$id", stampedWord, buffer.int)
                }
                assertEquals(0, buffer.remaining())
                lastId = id
                pool.releaseFromSender(slot)
            }
        }

        try {
            val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS)
            start.countDown()
            producer.get(remainingNanos(deadlineNanos), TimeUnit.NANOSECONDS)
            consumer.get(remainingNanos(deadlineNanos), TimeUnit.NANOSECONDS)
        } finally {
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS))
        }

        val metrics = pool.metrics()
        assertEquals(FRAME_COUNT.toLong(), metrics.publishedFrames)
        assertEquals(0, metrics.readySlots)
        assertEquals(4, metrics.freeSlots)
        assertEquals(
            metrics.publishedFrames,
            metrics.deliveredFrames + metrics.overflowDroppedFrames,
        )
        assertTrue("Stress test must deliver at least one frame", metrics.deliveredFrames > 0)
        println(
            "PCM_STRESS published=${metrics.publishedFrames} " +
                "delivered=${metrics.deliveredFrames} " +
                "overflow=${metrics.overflowDroppedFrames} " +
                "contention=${metrics.contentionDroppedFrames}",
        )
    }

    private fun stamp(slot: PcmFrameSlot, id: Int) {
        val buffer = ByteBuffer.wrap(slot.pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        while (buffer.remaining() >= Int.SIZE_BYTES) buffer.putInt(id xor PATTERN_MASK)
    }

    private fun remainingNanos(deadlineNanos: Long): Long =
        (deadlineNanos - System.nanoTime()).coerceAtLeast(1L)

    private companion object {
        const val FRAME_COUNT = 100_000
        const val PATTERN_MASK = 0x5A5A5A5A
        const val TIMEOUT_SECONDS = 20L
    }
}
