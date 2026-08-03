package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.Win32Exception;
import com.sun.jna.platform.win32.WinBase;

import java.util.Objects;

final class JnaWasapiStream implements WasapiStream {
    private static final int FRAME_SIZE_BYTES = 4;
    private static final int WAIT_TIMEOUT = 0x0000_0102;

    private final Thread ownerThread = Thread.currentThread();
    private final NativeResourceStack resources;
    private final AudioClient3 audioClient;
    private final AudioRenderClient renderClient;
    private final WinEvent renderEvent;
    private final WinEvent stopEvent;
    private final WasapiStreamInfo info;
    private final Win32WaitSet waitSet;
    private final Object stopMonitor = new Object();

    private WinEvent publishedStopEvent;
    private boolean primed;
    private boolean started;
    private boolean closed;
    private volatile boolean stopRequested;

    JnaWasapiStream(
            NativeResourceStack resources,
            AudioClient3 audioClient,
            AudioRenderClient renderClient,
            WinEvent renderEvent,
            WinEvent stopEvent,
            int bufferFrames,
            int periodFrames
    ) {
        this(
                resources,
                audioClient,
                renderClient,
                renderEvent,
                stopEvent,
                bufferFrames,
                periodFrames,
                Win32WaitSet.nativeWaitFunction()
        );
    }

    JnaWasapiStream(
            NativeResourceStack resources,
            AudioClient3 audioClient,
            AudioRenderClient renderClient,
            WinEvent renderEvent,
            WinEvent stopEvent,
            int bufferFrames,
            int periodFrames,
            Win32WaitSet.WaitFunction waitFunction
    ) {
        this.resources = Objects.requireNonNull(resources, "Resources must not be null");
        this.audioClient = Objects.requireNonNull(audioClient, "Audio client must not be null");
        this.renderClient = Objects.requireNonNull(renderClient, "Render client must not be null");
        this.renderEvent = Objects.requireNonNull(renderEvent, "Render event must not be null");
        this.stopEvent = Objects.requireNonNull(stopEvent, "Stop event must not be null");
        this.info = new WasapiStreamInfo(bufferFrames, periodFrames, FRAME_SIZE_BYTES);
        this.waitSet = this.resources.push(new Win32WaitSet(
                renderEvent.handle(),
                stopEvent.handle(),
                waitFunction
        ));
        synchronized(stopMonitor) {
            publishedStopEvent = stopEvent;
        }
    }

    @Override
    public WasapiStreamInfo info() {
        requireOwnerThread();
        return info;
    }

    @Override
    public void primeSilence() {
        requireUsableOwner();
        if(primed) {
            return;
        }
        acquireAndRelease(info.bufferFrames(), true, null, 0, 0);
        primed = true;
    }

    @Override
    public void start() {
        requireUsableOwner();
        if(started) {
            return;
        }
        if(!primed) {
            throw new IllegalStateException("WASAPI stream must be primed before start");
        }
        JnaWasapiStreamFactory.checkHresult("IAudioClient.Start", audioClient.start());
        started = true;
    }

    @Override
    public WasapiWaitResult awaitEvent() {
        requireUsableOwner();
        if(!started) {
            throw new IllegalStateException("WASAPI stream must be started before awaiting events");
        }
        while(true) {
            int waitResult = waitSet.await();
            if(waitResult == WinBase.WAIT_OBJECT_0) {
                return WasapiWaitResult.AUDIO_READY;
            }
            if(waitResult == WinBase.WAIT_OBJECT_0 + 1) {
                return WasapiWaitResult.STOP_REQUESTED;
            }
            if(waitResult == WAIT_TIMEOUT) {
                if(stopRequested) {
                    return WasapiWaitResult.STOP_REQUESTED;
                }
                continue;
            }
            if(waitResult == WinBase.WAIT_FAILED) {
                throw new Win32Exception(Kernel32.INSTANCE.GetLastError());
            }
            throw new IllegalStateException(
                    "WaitForMultipleObjects returned an unexpected result: "
                            + Integer.toUnsignedString(waitResult)
            );
        }
    }

    @Override
    public int writableFrames() {
        requireUsableOwner();
        JnaWasapiStreamFactory.checkHresult(
                "IAudioClient.GetCurrentPadding",
                audioClient.getCurrentPadding()
        );
        int padding = audioClient.currentPaddingFrames();
        if(padding < 0 || padding > info.bufferFrames()) {
            throw new IllegalStateException(
                    "IAudioClient.GetCurrentPadding returned an invalid value: padding="
                            + padding + ", buffer=" + info.bufferFrames()
            );
        }
        return info.bufferFrames() - padding;
    }

    @Override
    public void write(byte[] pcm, int offset, int frames, boolean entirelySilent) {
        requireUsableOwner();
        if(frames < 0 || frames > info.bufferFrames()) {
            throw new IllegalArgumentException(
                    "Frame count must be between zero and endpoint buffer frames: " + frames
            );
        }
        int bytes = Math.multiplyExact(frames, FRAME_SIZE_BYTES);
        byte[] checkedPcm = Objects.requireNonNull(pcm, "PCM data must not be null");
        Objects.checkFromIndexSize(offset, bytes, checkedPcm.length);
        if(frames == 0) {
            return;
        }
        acquireAndRelease(frames, entirelySilent, checkedPcm, offset, bytes);
    }

    @Override
    public void stop() {
        requireUsableOwner();
        stopIfStarted();
    }

    @Override
    public void signalStop() {
        synchronized(stopMonitor) {
            stopRequested = true;
            WinEvent currentStopEvent = publishedStopEvent;
            if(currentStopEvent != null) {
                currentStopEvent.signal();
            }
        }
    }

    @Override
    public void close() {
        requireOwnerThread();
        if(closed) {
            return;
        }
        closed = true;
        synchronized(stopMonitor) {
            publishedStopEvent = null;
        }

        Throwable firstFailure = null;
        try {
            stopIfStarted();
        } catch(Throwable failure) {
            firstFailure = failure;
        }
        try {
            resources.close();
        } catch(Throwable failure) {
            if(firstFailure == null) {
                firstFailure = failure;
            } else {
                firstFailure.addSuppressed(failure);
            }
        }
        if(firstFailure != null) {
            throw propagate(firstFailure);
        }
    }

    private void acquireAndRelease(
            int frames,
            boolean entirelySilent,
            byte[] pcm,
            int offset,
            int bytes
    ) {
        JnaWasapiStreamFactory.checkHresult(
                "IAudioRenderClient.GetBuffer",
                renderClient.getBuffer(frames)
        );

        Throwable primary = null;
        boolean bufferFilled = false;
        try {
            Pointer data = renderClient.currentBuffer();
            if(data == null || Pointer.nativeValue(data) == 0) {
                throw new IllegalStateException(
                        "IAudioRenderClient.GetBuffer returned a null native buffer"
                );
            }
            if(!entirelySilent) {
                data.write(0, pcm, offset, bytes);
            }
            bufferFilled = true;
        } catch(Throwable failure) {
            primary = failure;
            throw propagate(failure);
        } finally {
            try {
                JnaWasapiStreamFactory.checkHresult(
                        "IAudioRenderClient.ReleaseBuffer",
                        renderClient.releaseBuffer(frames, entirelySilent || !bufferFilled)
                );
            } catch(Throwable releaseFailure) {
                if(primary != null) {
                    primary.addSuppressed(releaseFailure);
                } else {
                    throw propagate(releaseFailure);
                }
            }
        }
    }

    private void stopIfStarted() {
        if(!started) {
            return;
        }
        int hresult = audioClient.stop();
        started = false;
        JnaWasapiStreamFactory.checkHresult("IAudioClient.Stop", hresult);
    }

    private void requireUsableOwner() {
        requireOwnerThread();
        if(closed) {
            throw new IllegalStateException("WASAPI stream is already closed");
        }
    }

    private void requireOwnerThread() {
        if(Thread.currentThread() != ownerThread) {
            throw new IllegalStateException(
                    "WASAPI stream method must run on the renderer thread that opened it"
            );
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
}
