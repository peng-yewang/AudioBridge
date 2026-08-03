package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.Win32Exception;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.ptr.IntByReference;

import java.util.Objects;

final class MmcssRegistration implements AutoCloseable {
    private final Thread ownerThread;
    private WinNT.HANDLE handle;

    private MmcssRegistration(Thread ownerThread, WinNT.HANDLE handle) {
        this.ownerThread = ownerThread;
        this.handle = handle;
    }

    static MmcssRegistration open(String taskName) {
        String checkedTaskName = Objects.requireNonNull(taskName, "MMCSS task name must not be null");
        WinNT.HANDLE handle = AvrtLibrary.INSTANCE.AvSetMmThreadCharacteristicsW(
                new WString(checkedTaskName),
                new IntByReference()
        );
        if(isNull(handle)) {
            throw new Win32Exception(Kernel32.INSTANCE.GetLastError());
        }
        return new MmcssRegistration(Thread.currentThread(), handle);
    }

    @Override
    public void close() {
        requireOwnerThread();
        WinNT.HANDLE currentHandle = handle;
        if(currentHandle == null) {
            return;
        }
        handle = null;
        if(!AvrtLibrary.INSTANCE.AvRevertMmThreadCharacteristics(currentHandle)) {
            throw new Win32Exception(Kernel32.INSTANCE.GetLastError());
        }
    }

    private void requireOwnerThread() {
        if(Thread.currentThread() != ownerThread) {
            throw new IllegalStateException("MMCSS registration must close on its owning thread");
        }
    }

    private static boolean isNull(WinNT.HANDLE handle) {
        return handle == null
                || handle.getPointer() == null
                || Pointer.nativeValue(handle.getPointer()) == 0;
    }
}
