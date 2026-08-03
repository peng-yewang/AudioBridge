package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Structure;

@Structure.FieldOrder({
        "wFormatTag",
        "nChannels",
        "nSamplesPerSec",
        "nAvgBytesPerSec",
        "nBlockAlign",
        "wBitsPerSample",
        "cbSize"
})
public final class WaveFormatEx extends Structure {
    public short wFormatTag;
    public short nChannels;
    public int nSamplesPerSec;
    public int nAvgBytesPerSec;
    public short nBlockAlign;
    public short wBitsPerSample;
    public short cbSize;

    public WaveFormatEx() {
        super(ALIGN_NONE);
    }

    public static WaveFormatEx desktopPcm() {
        WaveFormatEx format = new WaveFormatEx();
        format.wFormatTag = 1;
        format.nChannels = 2;
        format.nSamplesPerSec = 48_000;
        format.nAvgBytesPerSec = 192_000;
        format.nBlockAlign = 4;
        format.wBitsPerSample = 16;
        format.cbSize = 0;
        return format;
    }
}
