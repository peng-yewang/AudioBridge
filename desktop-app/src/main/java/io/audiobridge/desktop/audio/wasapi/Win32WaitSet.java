package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinNT;

import java.util.Objects;

/**
 * A fixed Windows handle set whose native call shape is prepared outside the render loop.
 */
final class Win32WaitSet implements AutoCloseable {
    private static final NativeLibrary KERNEL32 = NativeLibrary.getInstance("kernel32");
    private static final Function WAIT_FOR_MULTIPLE_OBJECTS = KERNEL32.getFunction(
            "WaitForMultipleObjects",
            Function.ALT_CONVENTION
    );

    private final Memory nativeHandles;
    private final Object[] nativeArguments;
    private boolean closed;

    Win32WaitSet(WinNT.HANDLE first, WinNT.HANDLE second) {
        WinNT.HANDLE checkedFirst = requireHandle(first, "First wait handle");
        WinNT.HANDLE checkedSecond = requireHandle(second, "Second wait handle");
        nativeHandles = new Memory(2L * Native.POINTER_SIZE);
        nativeHandles.setPointer(0, checkedFirst.getPointer());
        nativeHandles.setPointer(Native.POINTER_SIZE, checkedSecond.getPointer());
        nativeArguments = new Object[]{
                Integer.valueOf(2),
                nativeHandles,
                Integer.valueOf(0),
                Integer.valueOf(WinBase.INFINITE)
        };
    }

    int await() {
        if(closed) {
            throw new IllegalStateException("Windows wait set is already closed");
        }
        return WAIT_FOR_MULTIPLE_OBJECTS.invokeInt(nativeArguments);
    }

    @Override
    public void close() {
        if(closed) {
            return;
        }
        closed = true;
        nativeHandles.close();
    }

    private static WinNT.HANDLE requireHandle(WinNT.HANDLE handle, String name) {
        WinNT.HANDLE checkedHandle = Objects.requireNonNull(handle, name + " must not be null");
        if(checkedHandle.getPointer() == null
                || Pointer.nativeValue(checkedHandle.getPointer()) == 0) {
            throw new IllegalArgumentException(name + " must not be a null native handle");
        }
        return checkedHandle;
    }
}
