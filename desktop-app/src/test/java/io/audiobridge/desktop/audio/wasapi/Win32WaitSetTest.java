package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinNT;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Win32WaitSetTest {
    private static final int WAIT_TIMEOUT = 0x0000_0102;

    @Test
    void usesFiniteWaitSoTheOwnerCanObserveAStopSignalFailure() {
        AtomicInteger capturedTimeoutMillis = new AtomicInteger();
        try(Win32WaitSet waitSet = new Win32WaitSet(
                handle(1),
                handle(2),
                arguments -> {
                    capturedTimeoutMillis.set((Integer) arguments[3]);
                    return WAIT_TIMEOUT;
                }
        )) {
            assertEquals(WAIT_TIMEOUT, waitSet.await());
        }

        assertNotEquals(WinBase.INFINITE, capturedTimeoutMillis.get());
        assertTrue(capturedTimeoutMillis.get() > 0);
        assertTrue(capturedTimeoutMillis.get() <= 1_000);
    }

    private static WinNT.HANDLE handle(long value) {
        WinNT.HANDLE handle = new WinNT.HANDLE();
        handle.setPointer(Pointer.createConstant(value));
        return handle;
    }
}
