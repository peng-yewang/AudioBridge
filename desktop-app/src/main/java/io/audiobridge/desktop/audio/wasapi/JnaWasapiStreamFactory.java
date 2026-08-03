package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Ole32;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import io.audiobridge.desktop.audio.PcmAudioFormat;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

import static io.audiobridge.desktop.audio.wasapi.WasapiConstants.AUDCLNT_STREAMFLAGS_EVENTCALLBACK;
import static io.audiobridge.desktop.audio.wasapi.WasapiConstants.CLSCTX_ALL;
import static io.audiobridge.desktop.audio.wasapi.WasapiConstants.E_MULTIMEDIA;
import static io.audiobridge.desktop.audio.wasapi.WasapiConstants.E_RENDER;

public final class JnaWasapiStreamFactory implements WasapiStreamFactory {
    private static final int FRAME_SIZE_BYTES = 4;
    private final EventCreator eventCreator;

    public JnaWasapiStreamFactory() {
        this(WinEvent::create);
    }

    JnaWasapiStreamFactory(EventCreator eventCreator) {
        this.eventCreator = Objects.requireNonNull(eventCreator, "Event creator must not be null");
    }

    @Override
    public WasapiStream open(PcmAudioFormat format, WasapiRendererConfig config) {
        requireDesktopPcm(format);
        Objects.requireNonNull(config, "WASAPI renderer config must not be null");

        NativeResourceStack resources = new NativeResourceStack();
        JnaWasapiStream stream = null;
        try {
            resources.push(ComApartment.open());
            EndpointEvents events = createEndpointEvents(resources);
            WinEvent renderEvent = events.renderEvent();
            WinEvent stopEvent = events.stopEvent();

            MmDeviceEnumerator enumerator = resources.push(createEnumerator());
            MmDevice endpoint = resources.push(defaultRenderEndpoint(enumerator));
            AudioClient3 audioClient = resources.push(activateAudioClient(endpoint));

            WaveFormatEx waveFormat = WaveFormatEx.desktopPcm();
            waveFormat.write();
            int periodFrames = defaultSharedPeriod(audioClient, waveFormat);
            checkHresult(
                    "IAudioClient3.InitializeSharedAudioStream",
                    audioClient.initializeSharedAudioStream(
                            AUDCLNT_STREAMFLAGS_EVENTCALLBACK,
                            periodFrames,
                            waveFormat,
                            null
                    )
            );
            checkHresult(
                    "IAudioClient.SetEventHandle",
                    audioClient.setEventHandle(renderEvent.handle())
            );

            int bufferFrames = endpointBufferFrames(audioClient, periodFrames);
            AudioRenderClient renderClient = resources.push(renderClient(audioClient, bufferFrames));

            stream = new JnaWasapiStream(
                    resources,
                    audioClient,
                    renderClient,
                    renderEvent,
                    stopEvent,
                    bufferFrames,
                    periodFrames
            );
            stream.primeSilence();
            resources.push(MmcssRegistration.open("Audio"));
            return stream;
        } catch(Throwable failure) {
            closePartialStream(stream, resources, failure);
            throw propagate(failure);
        }
    }

    EndpointEvents createEndpointEvents(NativeResourceStack resources) {
        NativeResourceStack checkedResources =
                Objects.requireNonNull(resources, "Resources must not be null");
        WinEvent renderEvent = checkedResources.push(eventCreator.create(false));
        WinEvent stopEvent = checkedResources.push(eventCreator.create(true));
        return new EndpointEvents(renderEvent, stopEvent);
    }

    private static MmDeviceEnumerator createEnumerator() {
        PointerByReference result = new PointerByReference();
        checkHresult(
                "CoCreateInstance(MMDeviceEnumerator)",
                Ole32.INSTANCE.CoCreateInstance(
                        WasapiGuids.CLSID_MM_DEVICE_ENUMERATOR,
                        Pointer.NULL,
                        CLSCTX_ALL,
                        WasapiGuids.IID_MM_DEVICE_ENUMERATOR,
                        result
                ).intValue()
        );
        return new MmDeviceEnumerator(requirePointer(
                "CoCreateInstance(MMDeviceEnumerator)",
                result.getValue()
        ));
    }

    private static MmDevice defaultRenderEndpoint(MmDeviceEnumerator enumerator) {
        PointerByReference result = new PointerByReference();
        checkHresult(
                "IMMDeviceEnumerator.GetDefaultAudioEndpoint",
                enumerator.getDefaultAudioEndpoint(E_RENDER, E_MULTIMEDIA, result)
        );
        return new MmDevice(requirePointer(
                "IMMDeviceEnumerator.GetDefaultAudioEndpoint",
                result.getValue()
        ));
    }

    private static AudioClient3 activateAudioClient(MmDevice endpoint) {
        PointerByReference result = new PointerByReference();
        checkHresult(
                "IMMDevice.Activate(IAudioClient3)",
                endpoint.activate(
                        WasapiGuids.IID_AUDIO_CLIENT_3,
                        CLSCTX_ALL,
                        Pointer.NULL,
                        result
                )
        );
        return constructActivatedAudioClient(requirePointer(
                "IMMDevice.Activate(IAudioClient3)",
                result.getValue()
        ));
    }

    private static AudioClient3 constructActivatedAudioClient(Pointer activatedPointer) {
        return constructActivatedAudioClient(
                activatedPointer,
                AudioClient3::new,
                ComObject::releaseInterface
        );
    }

    static AudioClient3 constructActivatedAudioClient(
            Pointer activatedPointer,
            Function<Pointer, AudioClient3> constructor,
            Consumer<Pointer> releaser
    ) {
        Pointer checkedPointer = Objects.requireNonNull(
                activatedPointer,
                "Activated audio client pointer must not be null"
        );
        Function<Pointer, AudioClient3> checkedConstructor = Objects.requireNonNull(
                constructor,
                "Audio client constructor must not be null"
        );
        Consumer<Pointer> checkedReleaser = Objects.requireNonNull(
                releaser,
                "Audio client releaser must not be null"
        );
        try {
            return checkedConstructor.apply(checkedPointer);
        } catch(Throwable constructionFailure) {
            try {
                checkedReleaser.accept(checkedPointer);
            } catch(Throwable releaseFailure) {
                constructionFailure.addSuppressed(releaseFailure);
            }
            throw propagate(constructionFailure);
        }
    }

    private static int defaultSharedPeriod(AudioClient3 audioClient, WaveFormatEx format) {
        IntByReference defaultPeriod = new IntByReference();
        IntByReference fundamentalPeriod = new IntByReference();
        IntByReference minimumPeriod = new IntByReference();
        IntByReference maximumPeriod = new IntByReference();
        checkHresult(
                "IAudioClient3.GetSharedModeEnginePeriod",
                audioClient.getSharedModeEnginePeriod(
                        format,
                        defaultPeriod,
                        fundamentalPeriod,
                        minimumPeriod,
                        maximumPeriod
                )
        );

        int defaultFrames = defaultPeriod.getValue();
        int fundamentalFrames = fundamentalPeriod.getValue();
        int minimumFrames = minimumPeriod.getValue();
        int maximumFrames = maximumPeriod.getValue();
        if(defaultFrames <= 0
                || fundamentalFrames <= 0
                || minimumFrames <= 0
                || maximumFrames <= 0
                || minimumFrames > defaultFrames
                || defaultFrames > maximumFrames
                || fundamentalFrames > maximumFrames) {
            throw new IllegalStateException(
                    "IAudioClient3.GetSharedModeEnginePeriod returned invalid frames: default="
                            + defaultFrames + ", fundamental=" + fundamentalFrames + ", minimum="
                            + minimumFrames + ", maximum=" + maximumFrames
            );
        }
        return defaultFrames;
    }

    private static int endpointBufferFrames(AudioClient3 audioClient, int periodFrames) {
        IntByReference bufferFrames = new IntByReference();
        checkHresult("IAudioClient.GetBufferSize", audioClient.getBufferSize(bufferFrames));
        int value = bufferFrames.getValue();
        if(value <= 0) {
            throw new IllegalStateException(
                    "IAudioClient.GetBufferSize returned a non-positive buffer: " + value
            );
        }
        if(value < periodFrames) {
            throw new IllegalStateException(
                    "WASAPI endpoint buffer is smaller than one period: buffer=" + value
                            + ", period=" + periodFrames
            );
        }
        if(value > AudioRenderClient.MAXIMUM_CACHED_FRAMES) {
            throw new IllegalStateException(
                    "WASAPI endpoint buffer exceeds one second: buffer=" + value
                            + ", maximum=" + AudioRenderClient.MAXIMUM_CACHED_FRAMES
            );
        }
        Math.multiplyExact(value, FRAME_SIZE_BYTES);
        return value;
    }

    private static AudioRenderClient renderClient(AudioClient3 audioClient, int bufferFrames) {
        PointerByReference result = new PointerByReference();
        checkHresult(
                "IAudioClient.GetService(IAudioRenderClient)",
                audioClient.getService(WasapiGuids.IID_AUDIO_RENDER_CLIENT, result)
        );
        Pointer renderClientPointer = requirePointer(
                "IAudioClient.GetService(IAudioRenderClient)",
                result.getValue()
        );
        try {
            return new AudioRenderClient(renderClientPointer, bufferFrames);
        } catch(Throwable constructionFailure) {
            try {
                ComObject.releaseInterface(renderClientPointer);
            } catch(Throwable releaseFailure) {
                constructionFailure.addSuppressed(releaseFailure);
            }
            throw propagate(constructionFailure);
        }
    }

    static void checkHresult(String operation, int hresult) {
        if(hresult < 0) {
            throw new WasapiException(operation, hresult);
        }
    }

    private static Pointer requirePointer(String operation, Pointer pointer) {
        if(pointer == null || Pointer.nativeValue(pointer) == 0) {
            throw new IllegalStateException(operation + " returned a null COM pointer");
        }
        return pointer;
    }

    private static void requireDesktopPcm(PcmAudioFormat format) {
        PcmAudioFormat checkedFormat = Objects.requireNonNull(format, "PCM format must not be null");
        if(!PcmAudioFormat.DESKTOP_PCM.equals(checkedFormat)) {
            throw new IllegalArgumentException(
                    "WASAPI output supports only 48000 Hz, stereo, signed 16-bit little-endian PCM"
            );
        }
    }

    private static void closePartialStream(
            JnaWasapiStream stream,
            NativeResourceStack resources,
            Throwable failure
    ) {
        try {
            if(stream != null) {
                stream.close();
            } else {
                resources.close();
            }
        } catch(Throwable closeFailure) {
            failure.addSuppressed(closeFailure);
        }
    }

    private static RuntimeException propagate(Throwable failure) {
        if(failure instanceof RuntimeException runtimeFailure) {
            return runtimeFailure;
        }
        if(failure instanceof Error error) {
            throw error;
        }
        return new IllegalStateException("Unexpected checked WASAPI failure", failure);
    }

    @FunctionalInterface
    interface EventCreator {
        WinEvent create(boolean manualReset);
    }

    record EndpointEvents(WinEvent renderEvent, WinEvent stopEvent) {
    }
}
