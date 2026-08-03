package io.audiobridge.desktop.audio.wasapi;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import com.sun.jna.Function;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.platform.win32.Guid;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WasapiBindingContractTest {

    @Test
    void exposesExactCoreAudioConstants() {
        assertAll(
                () -> assertEquals(0, WasapiConstants.AUDCLNT_SHAREMODE_SHARED),
                () -> assertEquals(0x0004_0000, WasapiConstants.AUDCLNT_STREAMFLAGS_EVENTCALLBACK),
                () -> assertEquals(0x0000_0002, WasapiConstants.AUDCLNT_BUFFERFLAGS_SILENT),
                () -> assertEquals(0, WasapiConstants.E_RENDER),
                () -> assertEquals(1, WasapiConstants.E_MULTIMEDIA),
                () -> assertEquals(0x17, WasapiConstants.CLSCTX_ALL),
                () -> assertEquals(0, WasapiConstants.COINIT_MULTITHREADED)
        );
    }

    @Test
    void exposesCanonicalWindowsSdkGuids() {
        assertAll(
                () -> assertEquals("{BCDE0395-E52F-467C-8E3D-C4579291692E}",
                        WasapiGuids.CLSID_MM_DEVICE_ENUMERATOR.toGuidString()),
                () -> assertEquals("{A95664D2-9614-4F35-A746-DE8DB63617E6}",
                        WasapiGuids.IID_MM_DEVICE_ENUMERATOR.toGuidString()),
                () -> assertEquals("{7ED4EE07-8E67-4CD4-8C1A-2B7A5987AD42}",
                        WasapiGuids.IID_AUDIO_CLIENT_3.toGuidString()),
                () -> assertEquals("{F294ACFC-3146-4483-A7BF-ADDCA7C260E2}",
                        WasapiGuids.IID_AUDIO_RENDER_CLIENT.toGuidString())
        );
    }

    @Test
    void usesExactComVtableSlots() {
        assertAll(
                () -> assertEquals(4, MmDeviceEnumerator.GET_DEFAULT_AUDIO_ENDPOINT_SLOT),
                () -> assertEquals(3, MmDevice.ACTIVATE_SLOT),
                () -> assertEquals(4, AudioClient3.GET_BUFFER_SIZE_SLOT),
                () -> assertEquals(6, AudioClient3.GET_CURRENT_PADDING_SLOT),
                () -> assertEquals(10, AudioClient3.START_SLOT),
                () -> assertEquals(11, AudioClient3.STOP_SLOT),
                () -> assertEquals(13, AudioClient3.SET_EVENT_HANDLE_SLOT),
                () -> assertEquals(14, AudioClient3.GET_SERVICE_SLOT),
                () -> assertEquals(18, AudioClient3.GET_SHARED_MODE_ENGINE_PERIOD_SLOT),
                () -> assertEquals(20, AudioClient3.INITIALIZE_SHARED_AUDIO_STREAM_SLOT),
                () -> assertEquals(3, AudioRenderClient.GET_BUFFER_SLOT),
                () -> assertEquals(4, AudioRenderClient.RELEASE_BUFFER_SLOT)
        );
    }

    @Test
    void rawComWrappersRemainPackagePrivate() {
        assertAll(
                () -> assertFalse(Modifier.isPublic(ComObject.class.getModifiers())),
                () -> assertFalse(Modifier.isPublic(MmDeviceEnumerator.class.getModifiers())),
                () -> assertFalse(Modifier.isPublic(MmDevice.class.getModifiers())),
                () -> assertFalse(Modifier.isPublic(AudioClient3.class.getModifiers())),
                () -> assertFalse(Modifier.isPublic(AudioRenderClient.class.getModifiers()))
        );
    }

    @Test
    void comVtableFunctionsUseWindowsAlternateCallingConvention() {
        Function function = ComObject.vtableFunction(Pointer.createConstant(1));

        assertEquals(Function.ALT_CONVENTION, function.getCallingConvention());
    }

    @Test
    void stableDefaultsUseTenMillisecondPeriodsAndSixtyMillisecondPrebuffer() {
        WasapiRendererConfig config = WasapiRendererConfig.stableDefault();

        assertAll(
                () -> assertEquals(480, config.targetPeriodFrames()),
                () -> assertEquals(2_880, config.prebufferFrames()),
                () -> assertTrue(config.rebufferOnUnderflow()),
                () -> assertEquals(1_920, config.targetPeriodBytes(PcmAudioFormat.DESKTOP_PCM)),
                () -> assertEquals(11_520, config.prebufferBytes(PcmAudioFormat.DESKTOP_PCM))
        );
    }

    @Test
    void rejectsInvalidConfig() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new WasapiRendererConfig(0, 480, true)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new WasapiRendererConfig(480, 0, true)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new WasapiRendererConfig(480, 479, true))
        );
    }

    @Test
    void rejectsDesktopFrameByteOverflowAtConstructionAndAcceptsLargestSafeValue() {
        int largestSafeFrames = 536_870_911;
        WasapiRendererConfig largestSafe =
                new WasapiRendererConfig(largestSafeFrames, largestSafeFrames, true);

        IllegalArgumentException targetOverflow = assertThrows(
                IllegalArgumentException.class,
                () -> new WasapiRendererConfig(largestSafeFrames + 1, largestSafeFrames + 1, true)
        );
        IllegalArgumentException prebufferOverflow = assertThrows(
                IllegalArgumentException.class,
                () -> new WasapiRendererConfig(largestSafeFrames, largestSafeFrames + 1, true)
        );

        assertAll(
                () -> assertEquals(2_147_483_644,
                        largestSafe.targetPeriodBytes(PcmAudioFormat.DESKTOP_PCM)),
                () -> assertEquals(2_147_483_644,
                        largestSafe.prebufferBytes(PcmAudioFormat.DESKTOP_PCM)),
                () -> assertTrue(targetOverflow.getMessage().startsWith("Target period ")),
                () -> assertTrue(targetOverflow.getCause() instanceof ArithmeticException),
                () -> assertTrue(prebufferOverflow.getMessage().startsWith("Prebuffer ")),
                () -> assertTrue(prebufferOverflow.getCause() instanceof ArithmeticException)
        );
    }

    @Test
    void streamInfoRequiresPositiveFrameSafeValues() {
        WasapiStreamInfo info = new WasapiStreamInfo(2_880, 480, 4);

        assertAll(
                () -> assertEquals(11_520, info.bufferBytes()),
                () -> assertEquals(1_920, info.periodBytes()),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new WasapiStreamInfo(0, 480, 4)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new WasapiStreamInfo(2_880, 0, 4)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new WasapiStreamInfo(2_880, 480, 0)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new WasapiStreamInfo(1_073_741_824, 480, 4)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new WasapiStreamInfo(2_880, 1_073_741_824, 4))
        );
    }

    @Test
    void boundsTheEagerRenderFrameCacheToOneSecond() {
        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> new AudioRenderClient(
                        Pointer.createConstant(1),
                        AudioRenderClient.MAXIMUM_CACHED_FRAMES + 1
                )
        );

        assertAll(
                () -> assertEquals(48_000, AudioRenderClient.MAXIMUM_CACHED_FRAMES),
                () -> assertTrue(failure.getMessage().contains("one-second cache limit"))
        );
    }

    @Test
    void hresultFailureUsesUnsignedEightDigitHexadecimal() {
        WasapiException failure = new WasapiException("IAudioClient.Start", 0x8889_0004);

        assertAll(
                () -> assertEquals("IAudioClient.Start", failure.operation()),
                () -> assertEquals(0x8889_0004, failure.hresult()),
                () -> assertEquals("IAudioClient.Start failed with HRESULT 0x88890004",
                        failure.getMessage())
        );
    }

    @Test
    void nativeWrapperSignaturesMatchWindowsSdkAbi() throws NoSuchMethodException {
        assertAll(
                () -> assertSignature(MmDeviceEnumerator.class, "getDefaultAudioEndpoint", int.class,
                        int.class, int.class, PointerByReference.class),
                () -> assertSignature(MmDevice.class, "activate", int.class,
                        Guid.GUID.class, int.class, Pointer.class, PointerByReference.class),
                () -> assertSignature(AudioClient3.class, "getBufferSize", int.class,
                        IntByReference.class),
                () -> assertSignature(AudioClient3.class, "getCurrentPadding", int.class),
                () -> assertSignature(AudioClient3.class, "currentPaddingFrames", int.class),
                () -> assertSignature(AudioClient3.class, "start", int.class),
                () -> assertSignature(AudioClient3.class, "stop", int.class),
                () -> assertSignature(AudioClient3.class, "setEventHandle", int.class,
                        WinNT.HANDLE.class),
                () -> assertSignature(AudioClient3.class, "getService", int.class,
                        Guid.GUID.class, PointerByReference.class),
                () -> assertSignature(AudioClient3.class, "getSharedModeEnginePeriod", int.class,
                        WaveFormatEx.class, IntByReference.class, IntByReference.class,
                        IntByReference.class, IntByReference.class),
                () -> assertSignature(AudioClient3.class, "initializeSharedAudioStream", int.class,
                        int.class, int.class, WaveFormatEx.class, Guid.GUID.class),
                () -> assertSignature(AudioRenderClient.class, "getBuffer", int.class, int.class),
                () -> assertSignature(AudioRenderClient.class, "currentBuffer", Pointer.class),
                () -> assertSignature(AudioRenderClient.class, "releaseBuffer", int.class,
                        int.class, boolean.class),
                () -> assertSignature(AvrtLibrary.class, "AvSetMmThreadCharacteristicsW",
                        WinNT.HANDLE.class, WString.class, IntByReference.class),
                () -> assertSignature(AvrtLibrary.class, "AvRevertMmThreadCharacteristics",
                        boolean.class, WinNT.HANDLE.class)
        );
    }

    @Test
    void streamFactoryAndStreamAreFakeableWithoutNativeDevices() {
        AtomicReference<PcmAudioFormat> openedFormat = new AtomicReference<>();
        AtomicReference<WasapiRendererConfig> openedConfig = new AtomicReference<>();
        WasapiStream expectedStream = new FakeWasapiStream();
        WasapiStreamFactory factory = (format, config) -> {
            openedFormat.set(format);
            openedConfig.set(config);
            return expectedStream;
        };
        WasapiRendererConfig config = WasapiRendererConfig.stableDefault();

        WasapiStream opened = factory.open(PcmAudioFormat.DESKTOP_PCM, config);

        assertAll(
                () -> assertSame(expectedStream, opened),
                () -> assertSame(PcmAudioFormat.DESKTOP_PCM, openedFormat.get()),
                () -> assertSame(config, openedConfig.get()),
                () -> assertEquals(WasapiWaitResult.AUDIO_READY, opened.awaitEvent())
        );
    }

    private static void assertSignature(
            Class<?> owner,
            String name,
            Class<?> returnType,
            Class<?>... parameterTypes
    ) throws NoSuchMethodException {
        Method method = owner.getDeclaredMethod(name, parameterTypes);
        assertEquals(returnType, method.getReturnType());
    }

    private static final class FakeWasapiStream implements WasapiStream {
        @Override
        public WasapiStreamInfo info() {
            return new WasapiStreamInfo(2_880, 480, 4);
        }

        @Override
        public void primeSilence() {
        }

        @Override
        public void start() {
        }

        @Override
        public WasapiWaitResult awaitEvent() {
            return WasapiWaitResult.AUDIO_READY;
        }

        @Override
        public int writableFrames() {
            return 480;
        }

        @Override
        public void write(byte[] pcm, int offset, int frames, boolean entirelySilent) {
        }

        @Override
        public void stop() {
        }

        @Override
        public void signalStop() {
        }

        @Override
        public void close() {
        }
    }
}
