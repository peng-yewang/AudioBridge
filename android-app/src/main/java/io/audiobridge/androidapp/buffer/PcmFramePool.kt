package io.audiobridge.androidapp.buffer

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class PcmFramePool {
    private val slots = Array(CAPACITY_SLOTS) { PcmFrameSlot() }
    private val freeSlots = ArrayBlockingQueue<PcmFrameSlot>(CAPACITY_SLOTS)
    private val readySlots = ArrayBlockingQueue<PcmFrameSlot>(CAPACITY_SLOTS)

    private val publishedFrames = AtomicLong()
    private val deliveredFrames = AtomicLong()
    private val overflowDroppedFrames = AtomicLong()
    private val contentionDroppedFrames = AtomicLong()
    private val logicalReadySlots = AtomicInteger()
    private val readyHighWatermark = AtomicInteger()

    init {
        slots.forEach { slot -> check(freeSlots.offer(slot)) }
    }

    fun acquireForCapture(): PcmFrameSlot? {
        freeSlots.poll()?.let { slot ->
            slot.transfer(
                expected = PcmFrameSlotOwnership.FREE,
                next = PcmFrameSlotOwnership.CAPTURE,
                operation = "acquireForCapture",
            )
            return slot
        }

        readySlots.poll()?.let { slot ->
            slot.transfer(
                expected = PcmFrameSlotOwnership.READY,
                next = PcmFrameSlotOwnership.CAPTURE,
                operation = "overflow acquireForCapture",
            )
            check(logicalReadySlots.decrementAndGet() >= 0) { "Ready slot count became negative" }
            overflowDroppedFrames.incrementAndGet()
            return slot
        }

        contentionDroppedFrames.incrementAndGet()
        return null
    }

    fun publish(slot: PcmFrameSlot) {
        requirePoolSlot(slot)
        slot.transfer(
            expected = PcmFrameSlotOwnership.CAPTURE,
            next = PcmFrameSlotOwnership.READY,
            operation = "publish",
        )

        val readyDepth = logicalReadySlots.incrementAndGet()
        publishedFrames.incrementAndGet()
        readyHighWatermark.accumulateAndGet(readyDepth, ::maxOf)
        check(readySlots.offer(slot)) { "Ready queue rejected a pool-owned slot" }
    }

    fun releaseFromCapture(slot: PcmFrameSlot) {
        requirePoolSlot(slot)
        slot.transfer(
            expected = PcmFrameSlotOwnership.CAPTURE,
            next = PcmFrameSlotOwnership.FREE,
            operation = "releaseFromCapture",
        )
        check(freeSlots.offer(slot)) { "Free queue rejected a pool-owned slot" }
    }

    fun pollReady(timeoutMillis: Long): PcmFrameSlot? {
        require(timeoutMillis >= 0) { "Timeout must not be negative" }
        val slot = if (timeoutMillis == 0L) {
            readySlots.poll()
        } else {
            readySlots.poll(timeoutMillis, TimeUnit.MILLISECONDS)
        } ?: return null

        slot.transfer(
            expected = PcmFrameSlotOwnership.READY,
            next = PcmFrameSlotOwnership.SENDER,
            operation = "pollReady",
        )
        check(logicalReadySlots.decrementAndGet() >= 0) { "Ready slot count became negative" }
        deliveredFrames.incrementAndGet()
        return slot
    }

    fun releaseFromSender(slot: PcmFrameSlot) {
        requirePoolSlot(slot)
        slot.transfer(
            expected = PcmFrameSlotOwnership.SENDER,
            next = PcmFrameSlotOwnership.FREE,
            operation = "releaseFromSender",
        )
        check(freeSlots.offer(slot)) { "Free queue rejected a pool-owned slot" }
    }

    fun reset() {
        readySlots.clear()
        freeSlots.clear()
        slots.forEach { slot ->
            slot.forceFree()
            check(freeSlots.offer(slot))
        }
        logicalReadySlots.set(0)
        publishedFrames.set(0)
        deliveredFrames.set(0)
        overflowDroppedFrames.set(0)
        contentionDroppedFrames.set(0)
        readyHighWatermark.set(0)
    }

    fun metrics(): PcmFramePoolMetrics =
        PcmFramePoolMetrics(
            capacitySlots = CAPACITY_SLOTS,
            freeSlots = freeSlots.size,
            readySlots = readySlots.size,
            publishedFrames = publishedFrames.get(),
            deliveredFrames = deliveredFrames.get(),
            overflowDroppedFrames = overflowDroppedFrames.get(),
            contentionDroppedFrames = contentionDroppedFrames.get(),
            readyHighWatermark = readyHighWatermark.get(),
        )

    private fun requirePoolSlot(slot: PcmFrameSlot) {
        require(slots.any { candidate -> candidate === slot }) { "Slot does not belong to this pool" }
    }

    companion object {
        const val CAPACITY_SLOTS = 4
    }
}
