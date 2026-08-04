package io.audiobridge.androidapp.buffer

import java.util.concurrent.atomic.AtomicReference

class PcmFrameSlot internal constructor() {
    val pcmBytes = ByteArray(PCM_BYTE_COUNT)
    val wireBytes = ByteArray(WIRE_BYTE_COUNT)

    private val ownership = AtomicReference(PcmFrameSlotOwnership.FREE)

    internal fun transfer(
        expected: PcmFrameSlotOwnership,
        next: PcmFrameSlotOwnership,
        operation: String,
    ) {
        if (!ownership.compareAndSet(expected, next)) {
            throw IllegalStateException(
                "$operation requires $expected ownership, but slot is ${ownership.get()}",
            )
        }
    }

    internal fun forceFree() {
        ownership.set(PcmFrameSlotOwnership.FREE)
    }

    companion object {
        const val PCM_BYTE_COUNT = 3840
        const val WIRE_BYTE_COUNT = 3875
    }
}

internal enum class PcmFrameSlotOwnership {
    FREE,
    CAPTURE,
    READY,
    SENDER,
}
