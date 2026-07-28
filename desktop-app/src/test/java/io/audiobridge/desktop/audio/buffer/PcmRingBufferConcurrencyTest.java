package io.audiobridge.desktop.audio.buffer;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PcmRingBufferConcurrencyTest {
    private static final int FRAME_COUNT = 100_000;

    @Test
    void failedTryLockDropsWholeWriteAndReturnsEmptyReadWithoutWaiting() {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            ReentrantLock lock = new ReentrantLock(false);
            PcmRingBuffer buffer = new PcmRingBuffer(16, 4, lock);
            CountDownLatch locked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicReference<Throwable> holderFailure = new AtomicReference<>();
            Thread holder = new Thread(() -> {
                lock.lock();
                try {
                    locked.countDown();
                    release.await();
                } catch(InterruptedException e) {
                    Thread.currentThread().interrupt();
                    holderFailure.set(e);
                } finally {
                    lock.unlock();
                }
            }, "ring-lock-holder");
            holder.start();
            locked.await();

            try {
                assertEquals(0, buffer.write(frame(7), 0, 4));
                assertEquals(0, buffer.read(new byte[4], 0, 4));
                assertEquals(4, buffer.metrics().contentionDroppedBytes());
                assertEquals(1, buffer.metrics().underflowCount());
                assertEquals(0, buffer.metrics().bufferedBytes());
            } finally {
                release.countDown();
                holder.join();
            }
            assertNull(holderFailure.get());
        });
    }

    @Test
    void preservesAlignedUntornFramesAcrossConcurrentProducerAndConsumer() {
        assertTimeoutPreemptively(Duration.ofSeconds(15), () -> {
            PcmRingBuffer buffer = new PcmRingBuffer(4096, 4);
            CountDownLatch start = new CountDownLatch(1);
            AtomicBoolean producerDone = new AtomicBoolean();
            AtomicInteger verifiedFrames = new AtomicInteger();
            AtomicReference<Throwable> failure = new AtomicReference<>();

            Thread producer = new Thread(() -> {
                try {
                    start.await();
                    byte[] pcmFrame = new byte[4];
                    for(int frameId = 0; frameId < FRAME_COUNT; frameId++) {
                        encode(frameId, pcmFrame);
                        buffer.write(pcmFrame, 0, pcmFrame.length);
                    }
                } catch(Throwable e) {
                    failure.compareAndSet(null, e);
                } finally {
                    producerDone.set(true);
                }
            }, "ring-producer");

            Thread consumer = new Thread(() -> {
                try {
                    start.await();
                    byte[] batch = new byte[256];
                    int previousFrameId = -1;
                    while(!producerDone.get() || buffer.metrics().bufferedBytes() > 0) {
                        int read = buffer.read(batch, 0, batch.length);
                        if(read == 0) {
                            Thread.onSpinWait();
                            continue;
                        }
                        assertEquals(0, read % 4, "read returned a partial sample frame");
                        for(int offset = 0; offset < read; offset += 4) {
                            int frameId = decodeAndValidate(batch, offset);
                            assertTrue(
                                    frameId > previousFrameId,
                                    "frame ids must remain ordered; previous="
                                            + previousFrameId + ", current=" + frameId
                            );
                            previousFrameId = frameId;
                            verifiedFrames.incrementAndGet();
                        }
                    }
                } catch(Throwable e) {
                    failure.compareAndSet(null, e);
                }
            }, "ring-consumer");

            producer.start();
            consumer.start();
            start.countDown();
            producer.join();
            consumer.join();

            assertNull(failure.get(), () -> "Concurrent transfer failed: " + failure.get());
            assertTrue(verifiedFrames.get() > 0, "consumer must verify at least one frame");
            assertEquals(0, buffer.metrics().bufferedBytes());
            long explicitlyDropped = buffer.metrics().overflowDroppedBytes()
                    + buffer.metrics().contentionDroppedBytes();
            assertEquals(
                    FRAME_COUNT * 4L,
                    buffer.metrics().totalReadBytes() + explicitlyDropped
            );
        });
    }

    private static byte[] frame(int frameId) {
        byte[] result = new byte[4];
        encode(frameId, result);
        return result;
    }

    private static void encode(int frameId, byte[] target) {
        target[0] = (byte) (frameId >>> 16);
        target[1] = (byte) (frameId >>> 8);
        target[2] = (byte) frameId;
        target[3] = checksum(target[0], target[1], target[2]);
    }

    private static int decodeAndValidate(byte[] source, int offset) {
        byte expectedChecksum = checksum(source[offset], source[offset + 1], source[offset + 2]);
        assertEquals(expectedChecksum, source[offset + 3], "torn PCM sample frame");
        return (source[offset] & 0xFF) << 16
                | (source[offset + 1] & 0xFF) << 8
                | source[offset + 2] & 0xFF;
    }

    private static byte checksum(byte first, byte second, byte third) {
        return (byte) (first * 31 ^ second * 17 ^ third ^ 0x5A);
    }
}
