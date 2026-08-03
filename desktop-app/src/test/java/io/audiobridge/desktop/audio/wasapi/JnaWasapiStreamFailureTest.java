package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Callback;
import com.sun.jna.CallbackReference;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Win32Exception;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.win32.StdCallLibrary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledOnOs(OS.WINDOWS)
class JnaWasapiStreamFailureTest {
    private static final int WAIT_TIMEOUT = 0x0000_0102;

    @Test
    void timedWaitObservesStopRequestEvenWhenSetEventFails() {
        try(NativeStreamFixture fixture = new NativeStreamFixture(arguments -> WAIT_TIMEOUT)) {
            fixture.stream().primeSilence();
            fixture.stream().start();

            assertThrows(Win32Exception.class, fixture.stream()::signalStop);

            assertEquals(WasapiWaitResult.STOP_REQUESTED, fixture.stream().awaitEvent());
        }
    }

    @Test
    void invalidNativeBufferIsReleasedAsSilence() {
        try(NativeStreamFixture fixture = new NativeStreamFixture(arguments -> WAIT_TIMEOUT)) {
            fixture.returnNullBuffer();

            IllegalStateException failure = assertThrows(
                    IllegalStateException.class,
                    () -> fixture.stream().write(new byte[]{1, 2, 3, 4}, 0, 1, false)
            );

            assertTrue(failure.getMessage().contains("null native buffer"));
            assertEquals(1, fixture.releasedFrames());
            assertEquals(WasapiConstants.AUDCLNT_BUFFERFLAGS_SILENT, fixture.releaseFlags());
        }
    }

    private static final class NativeStreamFixture implements AutoCloseable {
        private static final int BUFFER_FRAMES = 8;

        private final List<Callback> callbacks = new ArrayList<>();
        private final List<Memory> nativeMemory = new ArrayList<>();
        private final Memory audioBuffer = new Memory((long) BUFFER_FRAMES * 4);
        private final AtomicInteger releasedFrames = new AtomicInteger(-1);
        private final AtomicInteger releaseFlags = new AtomicInteger(-1);
        private final JnaWasapiStream stream;
        private boolean returnNullBuffer;

        private NativeStreamFixture(Win32WaitSet.WaitFunction waitFunction) {
            Memory audioClientObject = comObject(12);
            Memory renderClientObject = comObject(5);
            install(audioClientObject, AudioClient3.GET_CURRENT_PADDING_SLOT,
                    (CurrentPaddingCallback) (ignored, padding) -> {
                        padding.setInt(0, 0);
                        return 0;
                    });
            install(audioClientObject, AudioClient3.START_SLOT,
                    (NoArgumentCallback) ignored -> 0);
            install(audioClientObject, AudioClient3.STOP_SLOT,
                    (NoArgumentCallback) ignored -> 0);
            install(renderClientObject, AudioRenderClient.GET_BUFFER_SLOT,
                    (GetBufferCallback) (ignored, frames, data) -> {
                        data.setPointer(0, returnNullBuffer ? null : audioBuffer);
                        return 0;
                    });
            install(renderClientObject, AudioRenderClient.RELEASE_BUFFER_SLOT,
                    (ReleaseBufferCallback) (ignored, frames, flags) -> {
                        releasedFrames.set(frames);
                        releaseFlags.set(flags);
                        return 0;
                    });

            stream = new JnaWasapiStream(
                    new NativeResourceStack(),
                    new AudioClient3(audioClientObject),
                    new AudioRenderClient(renderClientObject, BUFFER_FRAMES),
                    new WinEvent(handle(1)),
                    new WinEvent(handle(2)),
                    BUFFER_FRAMES,
                    2,
                    waitFunction
            );
        }

        private JnaWasapiStream stream() {
            return stream;
        }

        private void returnNullBuffer() {
            returnNullBuffer = true;
        }

        private int releasedFrames() {
            return releasedFrames.get();
        }

        private int releaseFlags() {
            return releaseFlags.get();
        }

        @Override
        public void close() {
            stream.close();
            audioBuffer.close();
            for(Memory memory : nativeMemory.reversed()) {
                memory.close();
            }
        }

        private Memory comObject(int slotCount) {
            Memory vtable = new Memory((long) slotCount * Native.POINTER_SIZE);
            vtable.clear();
            Memory object = new Memory(Native.POINTER_SIZE);
            object.setPointer(0, vtable);
            nativeMemory.add(vtable);
            nativeMemory.add(object);
            return object;
        }

        private void install(Memory object, int slot, Callback callback) {
            callbacks.add(callback);
            object.getPointer(0).setPointer(
                    (long) slot * Native.POINTER_SIZE,
                    CallbackReference.getFunctionPointer(callback)
            );
        }

        private static WinNT.HANDLE handle(long value) {
            WinNT.HANDLE handle = new WinNT.HANDLE();
            handle.setPointer(Pointer.createConstant(value));
            return handle;
        }
    }

    private interface CurrentPaddingCallback extends StdCallLibrary.StdCallCallback {
        int invoke(Pointer self, Pointer paddingFrames);
    }

    private interface NoArgumentCallback extends StdCallLibrary.StdCallCallback {
        int invoke(Pointer self);
    }

    private interface GetBufferCallback extends StdCallLibrary.StdCallCallback {
        int invoke(Pointer self, int frames, Pointer data);
    }

    private interface ReleaseBufferCallback extends StdCallLibrary.StdCallCallback {
        int invoke(Pointer self, int frames, int flags);
    }
}
