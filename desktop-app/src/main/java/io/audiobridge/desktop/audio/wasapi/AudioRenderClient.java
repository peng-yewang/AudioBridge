package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Pointer;
import com.sun.jna.ptr.PointerByReference;

final class AudioRenderClient extends ComObject {
    static final int GET_BUFFER_SLOT = 3;
    static final int RELEASE_BUFFER_SLOT = 4;
    static final int MAXIMUM_CACHED_FRAMES = 48_000;

    private static final Integer NO_FLAGS = Integer.valueOf(0);
    private static final Integer SILENT_FLAGS = Integer.valueOf(
            WasapiConstants.AUDCLNT_BUFFERFLAGS_SILENT
    );

    private final Integer[] frameArguments;
    private final PointerByReference nativeBuffer = new PointerByReference();
    private final ReusableNativePointer nativeBufferView = new ReusableNativePointer();
    private final ComVtableMethod getBuffer;
    private final ComVtableMethod releaseBuffer;

    AudioRenderClient(Pointer pointer, int maximumFrames) {
        super(pointer);
        frameArguments = preboxedFrames(maximumFrames);
        getBuffer = bindHresult(
                GET_BUFFER_SLOT,
                frameArguments[0],
                nativeBuffer.getPointer()
        );
        releaseBuffer = bindHresult(RELEASE_BUFFER_SLOT, frameArguments[0], NO_FLAGS);
    }

    int getBuffer(int requestedFrames) {
        nativeBuffer.setValue(null);
        getBuffer.setMethodArgument(0, frameArgument(requestedFrames));
        return getBuffer.invokeHresult();
    }

    Pointer currentBuffer() {
        nativeBufferView.readFrom(nativeBuffer);
        return nativeBufferView;
    }

    int releaseBuffer(int writtenFrames, boolean entirelySilent) {
        releaseBuffer.setMethodArgument(0, frameArgument(writtenFrames));
        releaseBuffer.setMethodArgument(1, entirelySilent ? SILENT_FLAGS : NO_FLAGS);
        return releaseBuffer.invokeHresult();
    }

    private Integer frameArgument(int frames) {
        return frameArguments[java.util.Objects.checkIndex(frames, frameArguments.length)];
    }

    private static Integer[] preboxedFrames(int maximumFrames) {
        if(maximumFrames <= 0) {
            throw new IllegalArgumentException(
                    "Maximum render frames must be positive: " + maximumFrames
            );
        }
        if(maximumFrames > MAXIMUM_CACHED_FRAMES) {
            throw new IllegalArgumentException(
                    "Maximum render frames exceed the one-second cache limit: " + maximumFrames
            );
        }
        Integer[] arguments = new Integer[Math.addExact(maximumFrames, 1)];
        for(int frames = 0; frames < arguments.length; frames++) {
            arguments[frames] = Integer.valueOf(frames);
        }
        return arguments;
    }
}
