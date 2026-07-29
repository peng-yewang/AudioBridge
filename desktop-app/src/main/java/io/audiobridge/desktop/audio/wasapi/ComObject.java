package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.COM.COMInvoker;

import java.util.Objects;

abstract class ComObject extends COMInvoker implements AutoCloseable {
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
        return _invokeNativeInt(slot, nativeArguments);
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
