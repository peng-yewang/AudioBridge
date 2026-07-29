package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Pointer;
import com.sun.jna.ptr.PointerByReference;

final class AudioRenderClient extends ComObject {
    static final int GET_BUFFER_SLOT = 3;
    static final int RELEASE_BUFFER_SLOT = 4;

    AudioRenderClient(Pointer pointer) {
        super(pointer);
    }

    int getBuffer(int requestedFrames, PointerByReference data) {
        return invokeHresult(GET_BUFFER_SLOT, requestedFrames, data);
    }

    int releaseBuffer(int writtenFrames, int flags) {
        return invokeHresult(RELEASE_BUFFER_SLOT, writtenFrames, flags);
    }
}
