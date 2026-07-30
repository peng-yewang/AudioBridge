package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Guid;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;

final class AudioClient3 extends ComObject {
    static final int GET_BUFFER_SIZE_SLOT = 4;
    static final int GET_CURRENT_PADDING_SLOT = 6;
    static final int START_SLOT = 10;
    static final int STOP_SLOT = 11;
    static final int SET_EVENT_HANDLE_SLOT = 13;
    static final int GET_SERVICE_SLOT = 14;
    static final int GET_SHARED_MODE_ENGINE_PERIOD_SLOT = 18;
    static final int INITIALIZE_SHARED_AUDIO_STREAM_SLOT = 20;

    private final IntByReference currentPaddingFrames = new IntByReference();
    private final ComVtableMethod getCurrentPadding;

    AudioClient3(Pointer pointer) {
        super(pointer);
        getCurrentPadding = bindHresult(
                GET_CURRENT_PADDING_SLOT,
                currentPaddingFrames.getPointer()
        );
    }

    int getBufferSize(IntByReference bufferFrames) {
        return invokeHresult(GET_BUFFER_SIZE_SLOT, bufferFrames);
    }

    int getCurrentPadding() {
        return getCurrentPadding.invokeHresult();
    }

    int currentPaddingFrames() {
        return currentPaddingFrames.getValue();
    }

    int start() {
        return invokeHresult(START_SLOT);
    }

    int stop() {
        return invokeHresult(STOP_SLOT);
    }

    int setEventHandle(WinNT.HANDLE eventHandle) {
        return invokeHresult(SET_EVENT_HANDLE_SLOT, eventHandle);
    }

    int getService(Guid.GUID interfaceId, PointerByReference service) {
        return invokeHresult(GET_SERVICE_SLOT, interfaceId, service);
    }

    int getSharedModeEnginePeriod(
            WaveFormatEx format,
            IntByReference defaultPeriodFrames,
            IntByReference fundamentalPeriodFrames,
            IntByReference minimumPeriodFrames,
            IntByReference maximumPeriodFrames
    ) {
        return invokeHresult(
                GET_SHARED_MODE_ENGINE_PERIOD_SLOT,
                format,
                defaultPeriodFrames,
                fundamentalPeriodFrames,
                minimumPeriodFrames,
                maximumPeriodFrames
        );
    }

    int initializeSharedAudioStream(
            int streamFlags,
            int periodFrames,
            WaveFormatEx format,
            Guid.GUID audioSessionGuid
    ) {
        return invokeHresult(
                INITIALIZE_SHARED_AUDIO_STREAM_SLOT,
                streamFlags,
                periodFrames,
                format,
                audioSessionGuid
        );
    }
}
