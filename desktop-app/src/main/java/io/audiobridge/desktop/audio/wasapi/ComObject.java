package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Function;
import com.sun.jna.Native;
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
        Object[] nativeArguments = new Object[arguments.length + 1];
        nativeArguments[0] = getPointer();
        System.arraycopy(arguments, 0, nativeArguments, 1, arguments.length);
        Pointer vtable = getPointer().getPointer(0);
        Pointer functionPointer = vtable.getPointer((long) slot * Native.POINTER_SIZE);
        return vtableFunction(functionPointer).invokeInt(nativeArguments);
    }

    static Function vtableFunction(Pointer functionPointer) {
        return Function.getFunction(functionPointer, Function.ALT_CONVENTION);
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
