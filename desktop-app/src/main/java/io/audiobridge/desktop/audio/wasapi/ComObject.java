package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Function;
import com.sun.jna.Pointer;
import com.sun.jna.PointerType;

import java.util.Objects;

abstract class ComObject extends PointerType implements AutoCloseable {
    static final int RELEASE_SLOT = 2;

    private final Thread ownerThread;
    private boolean closed;

    ComObject(Pointer pointer) {
        setPointer(Objects.requireNonNull(pointer, "COM pointer must not be null"));
        ownerThread = Thread.currentThread();
    }

    final int invokeHresult(int slot, Object... arguments) {
        return bindHresult(slot, arguments).invokeHresult();
    }

    final ComVtableMethod bindHresult(int slot, Object... arguments) {
        return ComVtableMethod.bind(getPointer(), slot, arguments);
    }

    static Function vtableFunction(Pointer functionPointer) {
        return Function.getFunction(functionPointer, Function.ALT_CONVENTION);
    }

    static void releaseInterface(Pointer interfacePointer) {
        ComVtableMethod.bind(interfacePointer, RELEASE_SLOT).invokeHresult();
    }

    @Override
    public final void close() {
        if(Thread.currentThread() != ownerThread) {
            throw new IllegalStateException("COM interface must release on its owning thread");
        }
        if(closed) {
            return;
        }
        closed = true;
        invokeHresult(RELEASE_SLOT);
    }
}
