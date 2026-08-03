package io.audiobridge.desktop.audio.wasapi;

import io.audiobridge.desktop.audio.PcmAudioFormat;

@FunctionalInterface
public interface WasapiStreamFactory {
    WasapiStream open(PcmAudioFormat format, WasapiRendererConfig config);
}
