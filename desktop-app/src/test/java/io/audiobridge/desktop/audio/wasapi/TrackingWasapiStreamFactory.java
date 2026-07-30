package io.audiobridge.desktop.audio.wasapi;

import io.audiobridge.desktop.audio.PcmAudioFormat;

import java.util.Objects;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;

final class TrackingWasapiStreamFactory implements WasapiStreamFactory {
    private final WasapiStreamFactory delegate;
    private final byte[] expectedTone;

    private volatile byte[] rendererFillArray;
    private volatile boolean oneRendererFillArray = true;
    private volatile boolean confirmedNonZeroToneByte;
    private volatile long confirmedToneBytes;
    private volatile long delegatedWriteCycles;
    private volatile Thread ownerThread;

    TrackingWasapiStreamFactory(WasapiStreamFactory delegate, byte[] expectedTone) {
        this.delegate = Objects.requireNonNull(delegate, "Delegate factory must not be null");
        this.expectedTone = Objects.requireNonNull(expectedTone, "Expected tone must not be null");
    }

    @Override
    public WasapiStream open(PcmAudioFormat format, WasapiRendererConfig config) {
        ownerThread = Thread.currentThread();
        WasapiStream stream = delegate.open(format, config);
        WasapiStreamInfo info = Objects.requireNonNull(
                stream.info(),
                "Delegate stream info must not be null"
        );
        if(expectedTone.length % info.frameSizeBytes() != 0) {
            throw new IllegalArgumentException("Expected tone must be sample-frame aligned");
        }
        return new TrackingWasapiStream(stream, info.frameSizeBytes());
    }

    void awaitOwnerExit() throws InterruptedException {
        Thread owner = ownerThread;
        if(owner != null && owner != Thread.currentThread()) {
            owner.join(TimeUnit.SECONDS.toMillis(10));
            assertFalse(owner.isAlive(), "WASAPI renderer thread survived bounded join");
        }
    }

    long confirmedToneBytes() {
        return confirmedToneBytes;
    }

    long delegatedWriteCycles() {
        return delegatedWriteCycles;
    }

    boolean confirmedNonZeroToneByte() {
        return confirmedNonZeroToneByte;
    }

    boolean reusedOneRendererFillArray() {
        return rendererFillArray != null && oneRendererFillArray;
    }

    private final class TrackingWasapiStream implements WasapiStream {
        private final WasapiStream delegateStream;
        private final int frameSizeBytes;

        private TrackingWasapiStream(WasapiStream delegateStream, int frameSizeBytes) {
            this.delegateStream = delegateStream;
            this.frameSizeBytes = frameSizeBytes;
        }

        @Override
        public WasapiStreamInfo info() {
            return delegateStream.info();
        }

        @Override
        public void primeSilence() {
            delegateStream.primeSilence();
        }

        @Override
        public void start() {
            delegateStream.start();
        }

        @Override
        public WasapiWaitResult awaitEvent() {
            return delegateStream.awaitEvent();
        }

        @Override
        public int writableFrames() {
            return delegateStream.writableFrames();
        }

        @Override
        public void write(byte[] pcm, int offset, int frames, boolean entirelySilent) {
            byte[] checkedPcm = Objects.requireNonNull(pcm, "PCM data must not be null");
            int bytes = Math.multiplyExact(frames, frameSizeBytes);
            Objects.checkFromIndexSize(offset, bytes, checkedPcm.length);
            observeRendererFillArray(checkedPcm);

            long confirmed = confirmedToneBytes;
            int confirmedIndex = Math.toIntExact(confirmed);
            int remainingToneBytes = expectedTone.length - confirmedIndex;
            int toneBytes = Math.min(bytes, remainingToneBytes);
            boolean containsNonZeroToneByte = false;
            boolean actualSilent = true;
            for(int index = 0; index < bytes; index++) {
                byte actual = checkedPcm[offset + index];
                if(actual != 0) {
                    actualSilent = false;
                }
                if(index < toneBytes) {
                    byte expected = expectedTone[confirmedIndex + index];
                    if(actual != expected) {
                        throw new AssertionError("PCM does not match the expected tone sequence");
                    }
                    if(actual != 0) {
                        containsNonZeroToneByte = true;
                    }
                } else if(actual != 0) {
                    throw new AssertionError("PCM after the expected tone must be zero-filled");
                }
            }
            if(entirelySilent != actualSilent) {
                throw new AssertionError("WASAPI silent flag does not match PCM content");
            }

            delegateStream.write(checkedPcm, offset, frames, entirelySilent);
            confirmedToneBytes = confirmed + toneBytes;
            confirmedNonZeroToneByte |= containsNonZeroToneByte;
            delegatedWriteCycles++;
        }

        @Override
        public void stop() {
            delegateStream.stop();
        }

        @Override
        public void signalStop() {
            delegateStream.signalStop();
        }

        @Override
        public void close() {
            delegateStream.close();
        }
    }

    private void observeRendererFillArray(byte[] pcm) {
        byte[] first = rendererFillArray;
        if(first == null) {
            rendererFillArray = pcm;
        } else if(first != pcm) {
            oneRendererFillArray = false;
        }
    }
}
