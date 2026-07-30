package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.PointerByReference;

/** Mutable pointer view used only by the owning renderer thread. */
final class ReusableNativePointer extends Pointer {
    ReusableNativePointer() {
        super(0L);
    }

    void readFrom(PointerByReference reference) {
        Pointer storage = reference.getPointer();
        long address = Native.POINTER_SIZE == Long.BYTES
                ? storage.getLong(0)
                : Integer.toUnsignedLong(storage.getInt(0));
        Pointer.nativeValue(this, address);
    }
}
