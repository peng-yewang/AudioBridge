package io.audiobridge.desktop.audio.wasapi;

final class WasapiConstants {
    static final int AUDCLNT_SHAREMODE_SHARED = 0;
    static final int AUDCLNT_STREAMFLAGS_EVENTCALLBACK = 0x0004_0000;
    static final int AUDCLNT_BUFFERFLAGS_SILENT = 0x0000_0002;
    static final int E_RENDER = 0;
    static final int E_MULTIMEDIA = 1;
    static final int CLSCTX_ALL = 0x17;
    static final int COINIT_MULTITHREADED = 0;

    private WasapiConstants() {
    }
}
