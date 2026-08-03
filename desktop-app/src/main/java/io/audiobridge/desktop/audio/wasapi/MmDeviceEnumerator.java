package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Pointer;
import com.sun.jna.ptr.PointerByReference;

final class MmDeviceEnumerator extends ComObject {
    static final int GET_DEFAULT_AUDIO_ENDPOINT_SLOT = 4;

    MmDeviceEnumerator(Pointer pointer) {
        super(pointer);
    }

    int getDefaultAudioEndpoint(int dataFlow, int role, PointerByReference endpoint) {
        return invokeHresult(GET_DEFAULT_AUDIO_ENDPOINT_SLOT, dataFlow, role, endpoint);
    }
}
