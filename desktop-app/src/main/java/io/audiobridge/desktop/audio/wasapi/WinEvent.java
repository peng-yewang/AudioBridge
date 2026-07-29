package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.Win32Exception;
import com.sun.jna.platform.win32.WinNT;

final class WinEvent implements AutoCloseable {
    private WinNT.HANDLE handle;

    private WinEvent(WinNT.HANDLE handle) {
        this.handle = handle;
    }

    static WinEvent create(boolean manualReset) {
        WinNT.HANDLE handle = Kernel32.INSTANCE.CreateEvent(null, manualReset, false, null);
        if(isNull(handle)) {
            throw new Win32Exception(Kernel32.INSTANCE.GetLastError());
        }
        return new WinEvent(handle);
    }

    WinNT.HANDLE handle() {
        if(handle == null) {
            throw new IllegalStateException("Windows event is already closed");
        }
        return handle;
    }

    void signal() {
        WinNT.HANDLE currentHandle = handle();
        if(!Kernel32.INSTANCE.SetEvent(currentHandle)) {
            throw new Win32Exception(Kernel32.INSTANCE.GetLastError());
        }
    }

    @Override
    public void close() {
        WinNT.HANDLE currentHandle = handle;
        if(currentHandle == null) {
            return;
        }
        handle = null;
        if(!Kernel32.INSTANCE.CloseHandle(currentHandle)) {
            throw new Win32Exception(Kernel32.INSTANCE.GetLastError());
        }
    }

    private static boolean isNull(WinNT.HANDLE handle) {
        return handle == null
                || handle.getPointer() == null
                || Pointer.nativeValue(handle.getPointer()) == 0;
    }
}
