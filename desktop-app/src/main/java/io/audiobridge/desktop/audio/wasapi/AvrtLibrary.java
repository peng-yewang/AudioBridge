package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Native;
import com.sun.jna.WString;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;

interface AvrtLibrary extends StdCallLibrary {
    AvrtLibrary INSTANCE = Native.load("Avrt", AvrtLibrary.class);

    WinNT.HANDLE AvSetMmThreadCharacteristicsW(WString taskName, IntByReference taskIndex);

    boolean AvRevertMmThreadCharacteristics(WinNT.HANDLE avrtHandle);
}
