package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Ole32;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.TimeUnit;

import static io.audiobridge.desktop.audio.wasapi.WasapiConstants.AUDCLNT_SHAREMODE_SHARED;
import static io.audiobridge.desktop.audio.wasapi.WasapiConstants.CLSCTX_ALL;
import static io.audiobridge.desktop.audio.wasapi.WasapiConstants.E_MULTIMEDIA;
import static io.audiobridge.desktop.audio.wasapi.WasapiConstants.E_RENDER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("windowsNative")
class WasapiEndpointFormatDiagnosticTest {
    private static final int S_OK = 0;
    private static final int S_FALSE = 1;
    private static final int AUDCLNT_E_UNSUPPORTED_FORMAT = 0x8889_0008;
    private static final int IS_FORMAT_SUPPORTED_SLOT = 7;
    private static final int GET_MIX_FORMAT_SLOT = 8;

    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    void reportsDefaultEndpointMixAndRequestedFormatSupport() {
        Assumptions.assumeTrue(
                System.getProperty("os.name", "").startsWith("Windows"),
                "WASAPI diagnostics require Windows"
        );

        NativeResourceStack resources = new NativeResourceStack();
        Pointer mixFormat = null;
        Pointer closestFormat = null;
        try {
            resources.push(ComApartment.open());

            PointerByReference enumeratorResult = new PointerByReference();
            JnaWasapiStreamFactory.checkHresult(
                    "CoCreateInstance(MMDeviceEnumerator)",
                    Ole32.INSTANCE.CoCreateInstance(
                            WasapiGuids.CLSID_MM_DEVICE_ENUMERATOR,
                            Pointer.NULL,
                            CLSCTX_ALL,
                            WasapiGuids.IID_MM_DEVICE_ENUMERATOR,
                            enumeratorResult
                    ).intValue()
            );
            MmDeviceEnumerator enumerator = resources.push(new MmDeviceEnumerator(
                    requirePointer("MMDeviceEnumerator", enumeratorResult.getValue())
            ));

            PointerByReference endpointResult = new PointerByReference();
            JnaWasapiStreamFactory.checkHresult(
                    "IMMDeviceEnumerator.GetDefaultAudioEndpoint",
                    enumerator.getDefaultAudioEndpoint(E_RENDER, E_MULTIMEDIA, endpointResult)
            );
            MmDevice endpoint = resources.push(new MmDevice(
                    requirePointer("Default endpoint", endpointResult.getValue())
            ));

            PointerByReference audioClientResult = new PointerByReference();
            JnaWasapiStreamFactory.checkHresult(
                    "IMMDevice.Activate(IAudioClient3)",
                    endpoint.activate(
                            WasapiGuids.IID_AUDIO_CLIENT_3,
                            CLSCTX_ALL,
                            Pointer.NULL,
                            audioClientResult
                    )
            );
            Pointer rawAudioClient = requirePointer(
                    "IAudioClient3",
                    audioClientResult.getValue()
            );
            AudioClient3 audioClient = resources.push(
                    JnaWasapiStreamFactory.constructActivatedAudioClient(
                            rawAudioClient,
                            AudioClient3::new,
                            ComObject::releaseInterface
                    )
            );

            PointerByReference mixFormatResult = new PointerByReference();
            JnaWasapiStreamFactory.checkHresult(
                    "IAudioClient.GetMixFormat",
                    audioClient.invokeHresult(GET_MIX_FORMAT_SLOT, mixFormatResult)
            );
            mixFormat = requirePointer("Mix format", mixFormatResult.getValue());

            WaveFormatEx requestedFormat = WaveFormatEx.desktopPcm();
            requestedFormat.write();
            PointerByReference closestFormatResult = new PointerByReference();
            int requestedSupport = audioClient.invokeHresult(
                    IS_FORMAT_SUPPORTED_SLOT,
                    AUDCLNT_SHAREMODE_SHARED,
                    requestedFormat,
                    closestFormatResult
            );
            closestFormat = closestFormatResult.getValue();

            IntByReference defaultPeriod = new IntByReference();
            IntByReference fundamentalPeriod = new IntByReference();
            IntByReference minimumPeriod = new IntByReference();
            IntByReference maximumPeriod = new IntByReference();
            int requestedPeriodResult = audioClient.getSharedModeEnginePeriod(
                    requestedFormat,
                    defaultPeriod,
                    fundamentalPeriod,
                    minimumPeriod,
                    maximumPeriod
            );
            int mixPeriodResult = audioClient.invokeHresult(
                    AudioClient3.GET_SHARED_MODE_ENGINE_PERIOD_SLOT,
                    mixFormat,
                    defaultPeriod,
                    fundamentalPeriod,
                    minimumPeriod,
                    maximumPeriod
            );

            System.out.printf("requested=%s%n", describe(requestedFormat.getPointer()));
            System.out.printf("mix=%s%n", describe(mixFormat));
            System.out.printf("IsFormatSupported(requested)=0x%08X%n", requestedSupport);
            if(closestFormat != null && Pointer.nativeValue(closestFormat) != 0) {
                System.out.printf("closest=%s%n", describe(closestFormat));
            }
            System.out.printf("GetSharedModeEnginePeriod(requested)=0x%08X%n", requestedPeriodResult);
            System.out.printf(
                    "GetSharedModeEnginePeriod(mix)=0x%08X default=%d fundamental=%d min=%d max=%d%n",
                    mixPeriodResult,
                    defaultPeriod.getValue(),
                    fundamentalPeriod.getValue(),
                    minimumPeriod.getValue(),
                    maximumPeriod.getValue()
            );

            assertEquals(S_OK, mixPeriodResult, "The endpoint mix format must have a valid period");
            assertTrue(
                    requestedSupport == S_OK
                            || requestedSupport == S_FALSE
                            || requestedSupport == AUDCLNT_E_UNSUPPORTED_FORMAT,
                    () -> String.format(
                            "Unexpected IsFormatSupported HRESULT: 0x%08X",
                            requestedSupport
                    )
            );
            if(requestedSupport == S_FALSE) {
                assertNotEquals(
                        0,
                        Pointer.nativeValue(closestFormat),
                        "S_FALSE must provide a closest shared-mode format"
                );
            } else {
                assertEquals(
                        0,
                        Pointer.nativeValue(closestFormat),
                        "S_OK or unsupported format must not return a closest match"
                );
            }
        } finally {
            freeTaskMemory(closestFormat);
            freeTaskMemory(mixFormat);
            resources.close();
        }
    }

    private static String describe(Pointer format) {
        int tag = Short.toUnsignedInt(format.getShort(0));
        int channels = Short.toUnsignedInt(format.getShort(2));
        int sampleRate = format.getInt(4);
        int averageBytes = format.getInt(8);
        int blockAlign = Short.toUnsignedInt(format.getShort(12));
        int bits = Short.toUnsignedInt(format.getShort(14));
        int extraBytes = Short.toUnsignedInt(format.getShort(16));
        String extension = extraBytes >= 22
                ? ", validBits=" + Short.toUnsignedInt(format.getShort(18))
                + ", channelMask=0x" + Integer.toHexString(format.getInt(20))
                + ", subFormatData1=" + format.getInt(24)
                : "";
        return "tag=0x" + Integer.toHexString(tag)
                + ", channels=" + channels
                + ", sampleRate=" + sampleRate
                + ", averageBytesPerSecond=" + averageBytes
                + ", blockAlign=" + blockAlign
                + ", bits=" + bits
                + ", cbSize=" + extraBytes
                + extension;
    }

    private static Pointer requirePointer(String name, Pointer pointer) {
        if(pointer == null || Pointer.nativeValue(pointer) == 0) {
            throw new IllegalStateException(name + " returned a null pointer");
        }
        return pointer;
    }

    private static void freeTaskMemory(Pointer pointer) {
        if(pointer != null && Pointer.nativeValue(pointer) != 0) {
            Ole32.INSTANCE.CoTaskMemFree(pointer);
        }
    }
}
