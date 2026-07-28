package io.audiobridge.desktop.audio.pipeline;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.protocol.message.AudioPacket;
import org.junit.jupiter.api.Test;

import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AudioPipelineTest {

    @Test
    void occupancyAccessorsDoNotRequireMetricsSnapshots() {
        AudioPipeline pipeline = new AudioPipeline(PcmAudioFormat.DESKTOP_PCM, 19_200);
        pipeline.start();
        pipeline.accept(audio(new byte[3_840]));

        assertAll(
                () -> assertEquals(19_200, pipeline.capacityBytes()),
                () -> assertEquals(3_840, pipeline.bufferedBytes()),
                () -> assertEquals(PcmAudioFormat.DESKTOP_PCM, pipeline.format())
        );
    }

    @Test
    void acceptsMatchingAlignedAudioAfterStart() {
        AudioPipeline pipeline = pipeline(16);
        byte[] pcm = frames(1, 2);
        pipeline.start();

        pipeline.accept(audio(11, 101, 48000, 2, pcm));

        byte[] destination = new byte[8];
        assertEquals(8, pipeline.read(destination, 0, destination.length));
        assertArrayEquals(pcm, destination);
        assertAll(
                () -> assertTrue(pipeline.metrics().running()),
                () -> assertEquals(1, pipeline.metrics().acceptedPacketCount()),
                () -> assertEquals(0, pipeline.metrics().rejectedPacketCount()),
                () -> assertEquals(11, pipeline.metrics().lastSequence()),
                () -> assertEquals(101, pipeline.metrics().lastTimestampMicros())
        );
    }

    @Test
    void rejectsMismatchedOrUnalignedAudioWithoutChangingTheBuffer() {
        AudioPipeline pipeline = pipeline(16);
        pipeline.start();

        assertThrows(IllegalArgumentException.class,
                () -> pipeline.accept(audio(1, 1, 44100, 2, frame(1))));
        assertThrows(IllegalArgumentException.class,
                () -> pipeline.accept(audio(2, 2, 48000, 1, frame(2))));
        assertThrows(IllegalArgumentException.class,
                () -> pipeline.accept(audio(3, 3, 48000, 2, new byte[6])));

        assertAll(
                () -> assertEquals(0, pipeline.metrics().buffer().bufferedBytes()),
                () -> assertEquals(0, pipeline.metrics().acceptedPacketCount()),
                () -> assertEquals(3, pipeline.metrics().rejectedPacketCount()),
                () -> assertEquals(-1, pipeline.metrics().lastSequence()),
                () -> assertEquals(-1, pipeline.metrics().lastTimestampMicros())
        );
    }

    @Test
    void rejectsUnsupportedConfiguredPcmFormat() {
        PcmAudioFormat unsupported =
                new PcmAudioFormat(48000, 2, 24, true, ByteOrder.LITTLE_ENDIAN);

        assertThrows(IllegalArgumentException.class, () -> new AudioPipeline(unsupported, 24));
    }

    @Test
    void rejectsPacketsBeforeStartAndAfterIdempotentStop() {
        AudioPipeline pipeline = pipeline(8);
        AudioPacket packet = audio(1, 2, 48000, 2, frame(1));

        assertThrows(IllegalStateException.class, () -> pipeline.accept(packet));
        pipeline.start();
        pipeline.stop();
        pipeline.stop();
        assertThrows(IllegalStateException.class, () -> pipeline.accept(packet));

        assertFalse(pipeline.metrics().running());
        assertEquals(2, pipeline.metrics().rejectedPacketCount());
        assertEquals(0, pipeline.metrics().buffer().bufferedBytes());
    }

    @Test
    void resetStopsAndClearsBufferCountersAndPacketTimeState() {
        AudioPipeline pipeline = pipeline(8);
        pipeline.start();
        pipeline.accept(audio(17, 1234, 48000, 2, frames(1, 2)));
        pipeline.read(new byte[4], 0, 4);

        pipeline.reset();
        pipeline.reset();

        AudioPipelineMetrics metrics = pipeline.metrics();
        assertAll(
                () -> assertFalse(metrics.running()),
                () -> assertEquals(0, metrics.acceptedPacketCount()),
                () -> assertEquals(0, metrics.rejectedPacketCount()),
                () -> assertEquals(-1, metrics.lastSequence()),
                () -> assertEquals(-1, metrics.lastTimestampMicros()),
                () -> assertEquals(0, metrics.buffer().bufferedBytes()),
                () -> assertEquals(0, metrics.buffer().totalWrittenBytes()),
                () -> assertEquals(0, metrics.buffer().totalReadBytes()),
                () -> assertEquals(0, metrics.buffer().highWatermarkBytes())
        );
    }

    @Test
    void exposesRingOverflowMetricsAndNewestAudio() {
        AudioPipeline pipeline = pipeline(8);
        pipeline.start();
        pipeline.accept(audio(1, 1, 48000, 2, frames(1, 2)));

        pipeline.accept(audio(2, 2, 48000, 2, frame(3)));

        byte[] destination = new byte[8];
        assertEquals(8, pipeline.read(destination, 0, 8));
        assertArrayEquals(frames(2, 3), destination);
        assertEquals(1, pipeline.metrics().buffer().overflowCount());
        assertEquals(4, pipeline.metrics().buffer().overflowDroppedBytes());
    }

    @Test
    void underflowReturnsActualBytesAndDoesNotGenerateSilence() {
        AudioPipeline pipeline = pipeline(8);
        pipeline.start();
        pipeline.accept(audio(1, 1, 48000, 2, frame(9)));
        byte[] destination = new byte[8];
        Arrays.fill(destination, (byte) 0x55);

        assertEquals(4, pipeline.read(destination, 0, 8));

        assertArrayEquals(
                new byte[]{9, 9, 9, 9, 0x55, 0x55, 0x55, 0x55},
                destination
        );
        assertEquals(1, pipeline.metrics().buffer().underflowCount());
    }

    @Test
    void resetWaitsForAnAcceptedWriteAndReturnsWithACompletelyEmptyPipeline() throws Exception {
        PausingReadWriteLock lifecycleLock = new PausingReadWriteLock();
        AudioPipeline pipeline = new AudioPipeline(
                PcmAudioFormat.DESKTOP_PCM,
                8,
                lifecycleLock
        );
        pipeline.start();
        AtomicBoolean resetReturned = new AtomicBoolean();

        Thread producer = new Thread(
                () -> pipeline.accept(audio(1, 2, 48000, 2, frame(7))),
                "pipeline-producer"
        );
        Thread resetter = new Thread(() -> {
            pipeline.reset();
            resetReturned.set(true);
        }, "pipeline-resetter");

        producer.start();
        assertTrue(lifecycleLock.awaitPausedAccept(5, TimeUnit.SECONDS));
        resetter.start();
        lifecycleLock.releaseAccept();
        producer.join(5_000);
        resetter.join(5_000);

        assertAll(
                () -> assertFalse(producer.isAlive()),
                () -> assertFalse(resetter.isAlive()),
                () -> assertTrue(resetReturned.get()),
                () -> assertFalse(pipeline.metrics().running()),
                () -> assertEquals(0, pipeline.metrics().acceptedPacketCount()),
                () -> assertEquals(0, pipeline.metrics().buffer().bufferedBytes()),
                () -> assertEquals(-1, pipeline.metrics().lastSequence()),
                () -> assertEquals(-1, pipeline.metrics().lastTimestampMicros())
        );
    }

    private static AudioPipeline pipeline(int capacityBytes) {
        return new AudioPipeline(PcmAudioFormat.DESKTOP_PCM, capacityBytes);
    }

    private static AudioPacket audio(
            long sequence,
            long timestamp,
            int sampleRate,
            int channels,
            byte[] pcm
    ) {
        return new AudioPacket(
                sequence,
                timestamp,
                sampleRate,
                (byte) channels,
                (short) 20,
                pcm
        );
    }

    private static AudioPacket audio(byte[] pcm) {
        return audio(1, 1, 48_000, 2, pcm);
    }

    private static byte[] frames(int... values) {
        byte[] result = new byte[values.length * 4];
        for(int index = 0; index < values.length; index++) {
            Arrays.fill(result, index * 4, index * 4 + 4, (byte) values[index]);
        }
        return result;
    }

    private static byte[] frame(int value) {
        return frames(value);
    }

    private static final class PausingReadWriteLock implements ReadWriteLock {
        private final ReentrantReadWriteLock delegate = new ReentrantReadWriteLock(false);
        private final CountDownLatch acceptPaused = new CountDownLatch(1);
        private final CountDownLatch releaseAccept = new CountDownLatch(1);
        private final Lock readLock = new PausingReadLock(delegate.readLock());

        @Override
        public Lock readLock() {
            return readLock;
        }

        @Override
        public Lock writeLock() {
            return delegate.writeLock();
        }

        private boolean awaitPausedAccept(long timeout, TimeUnit unit) throws InterruptedException {
            return acceptPaused.await(timeout, unit);
        }

        private void releaseAccept() {
            releaseAccept.countDown();
        }

        private final class PausingReadLock implements Lock {
            private final Lock delegateLock;

            private PausingReadLock(Lock delegateLock) {
                this.delegateLock = delegateLock;
            }

            @Override
            public boolean tryLock() {
                boolean acquired = delegateLock.tryLock();
                if(acquired) {
                    acceptPaused.countDown();
                    try {
                        releaseAccept.await();
                    } catch(InterruptedException e) {
                        Thread.currentThread().interrupt();
                        delegateLock.unlock();
                        throw new IllegalStateException("Interrupted while pausing accept", e);
                    }
                }
                return acquired;
            }

            @Override
            public void unlock() {
                delegateLock.unlock();
            }

            @Override
            public void lock() {
                delegateLock.lock();
            }

            @Override
            public void lockInterruptibly() throws InterruptedException {
                delegateLock.lockInterruptibly();
            }

            @Override
            public boolean tryLock(long time, TimeUnit unit) throws InterruptedException {
                return delegateLock.tryLock(time, unit);
            }

            @Override
            public Condition newCondition() {
                return delegateLock.newCondition();
            }
        }
    }
}
