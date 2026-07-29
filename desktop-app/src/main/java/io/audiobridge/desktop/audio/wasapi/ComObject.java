package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.COM.COMInvoker;

import java.util.Objects;

abstract class ComObject extends COMInvoker {
    ComObject(Pointer pointer) {
        setPointer(Objects.requireNonNull(pointer, "COM pointer must not be null"));
    }

    final int invokeHresult(int slot, Object... arguments) {
        Object[] nativeArguments = new Object[arguments.length + 1];
        nativeArguments[0] = getPointer();
        System.arraycopy(arguments, 0, nativeArguments, 1, arguments.length);
        return _invokeNativeInt(slot, nativeArguments);
    }
}
