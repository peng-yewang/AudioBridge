package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Ole32;

final class ComApartment implements AutoCloseable {
    private static final int S_OK = 0;
    private static final int S_FALSE = 1;

    private final Thread ownerThread;
    private boolean closed;

    private ComApartment(Thread ownerThread) {
        this.ownerThread = ownerThread;
    }

    static ComApartment open() {
        int hresult = Ole32.INSTANCE.CoInitializeEx(
                Pointer.NULL,
                WasapiConstants.COINIT_MULTITHREADED
        ).intValue();
        if(hresult != S_OK && hresult != S_FALSE) {
            throw new WasapiException("CoInitializeEx", hresult);
        }
        return new ComApartment(Thread.currentThread());
    }

    @Override
    public void close() {
        requireOwnerThread();
        if(closed) {
            return;
        }
        closed = true;
        Ole32.INSTANCE.CoUninitialize();
    }

    private void requireOwnerThread() {
        if(Thread.currentThread() != ownerThread) {
            throw new IllegalStateException("COM apartment must close on its owning thread");
        }
    }
}
