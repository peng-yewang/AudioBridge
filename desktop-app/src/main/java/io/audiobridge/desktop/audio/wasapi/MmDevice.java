package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Guid;
import com.sun.jna.ptr.PointerByReference;

final class MmDevice extends ComObject {
    static final int ACTIVATE_SLOT = 3;

    MmDevice(Pointer pointer) {
        super(pointer);
    }

    int activate(
            Guid.GUID interfaceId,
            int classContext,
            Pointer activationParameters,
            PointerByReference activatedInterface
    ) {
        return invokeHresult(
                ACTIVATE_SLOT,
                interfaceId,
                classContext,
                activationParameters,
                activatedInterface
        );
    }
}
