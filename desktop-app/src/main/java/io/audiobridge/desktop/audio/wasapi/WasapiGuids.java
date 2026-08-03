package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.platform.win32.Guid;

final class WasapiGuids {
    static final Guid.GUID CLSID_MM_DEVICE_ENUMERATOR =
            Guid.GUID.fromString("{BCDE0395-E52F-467C-8E3D-C4579291692E}");
    static final Guid.GUID IID_MM_DEVICE_ENUMERATOR =
            Guid.GUID.fromString("{A95664D2-9614-4F35-A746-DE8DB63617E6}");
    static final Guid.GUID IID_AUDIO_CLIENT_3 =
            Guid.GUID.fromString("{7ED4EE07-8E67-4CD4-8C1A-2B7A5987AD42}");
    static final Guid.GUID IID_AUDIO_RENDER_CLIENT =
            Guid.GUID.fromString("{F294ACFC-3146-4483-A7BF-ADDCA7C260E2}");

    private WasapiGuids() {
    }
}
