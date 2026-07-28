package io.audiobridge.desktop.audio.buffer;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

public final class PcmRingBuffer {
    private final int capacityBytes;
    private final int frameSizeBytes;
    private final byte[] data;
    private final ReentrantLock lock;
    private final AtomicLong totalWrittenBytes = new AtomicLong();
    private final AtomicLong totalReadBytes = new AtomicLong();
    private final AtomicLong overflowCount = new AtomicLong();
    private final AtomicLong overflowDroppedBytes = new AtomicLong();
    private final AtomicLong contentionDroppedBytes = new AtomicLong();
    private final AtomicLong underflowCount = new AtomicLong();

    private int readIndex;
    private int writeIndex;
    private volatile int bufferedBytes;
    private volatile int highWatermarkBytes;

    public PcmRingBuffer(int capacityBytes, int frameSizeBytes) {
        this(capacityBytes, frameSizeBytes, new ReentrantLock(false));
    }

    PcmRingBuffer(int capacityBytes, int frameSizeBytes, ReentrantLock lock) {
        if(frameSizeBytes <= 0) {
            throw new IllegalArgumentException(
                    "Sample-frame size must be positive: " + frameSizeBytes
            );
        }
        if(capacityBytes <= 0 || capacityBytes % frameSizeBytes != 0) {
            throw new IllegalArgumentException(
                    "Capacity must be positive and sample-frame aligned: " + capacityBytes
            );
        }
        this.capacityBytes = capacityBytes;
        this.frameSizeBytes = frameSizeBytes;
        this.lock = Objects.requireNonNull(lock, "Ring lock must not be null");
        this.data = new byte[capacityBytes];
    }

    public int write(byte[] source, int offset, int length) {
        validateRange(source, offset, length);
        if(length == 0) {
            return 0;
        }
        if(!lock.tryLock()) {
            contentionDroppedBytes.addAndGet(length);
            return 0;
        }
        try {
            int copyLength = Math.min(length, capacityBytes);
            int sourceIndex = offset + length - copyLength;
            int discardedInputBytes = length - copyLength;
            int discardedBufferedBytes = Math.max(
                    0,
                    bufferedBytes + copyLength - capacityBytes
            );
            int droppedBytes = discardedInputBytes + discardedBufferedBytes;

            if(discardedBufferedBytes > 0) {
                readIndex = advance(readIndex, discardedBufferedBytes);
                bufferedBytes -= discardedBufferedBytes;
            }
            if(droppedBytes > 0) {
                overflowCount.incrementAndGet();
                overflowDroppedBytes.addAndGet(droppedBytes);
            }

            copyIntoRing(source, sourceIndex, copyLength);
            bufferedBytes += copyLength;
            totalWrittenBytes.addAndGet(copyLength);
            if(bufferedBytes > highWatermarkBytes) {
                highWatermarkBytes = bufferedBytes;
            }
            return copyLength;
        } finally {
            lock.unlock();
        }
    }

    public int read(byte[] destination, int offset, int length) {
        validateRange(destination, offset, length);
        if(length == 0) {
            return 0;
        }
        if(!lock.tryLock()) {
            underflowCount.incrementAndGet();
            return 0;
        }
        try {
            int readLength = Math.min(length, bufferedBytes);
            copyFromRing(destination, offset, readLength);
            bufferedBytes -= readLength;
            totalReadBytes.addAndGet(readLength);
            if(readLength < length) {
                underflowCount.incrementAndGet();
            }
            return readLength;
        } finally {
            lock.unlock();
        }
    }

    public void clear() {
        lock.lock();
        try {
            readIndex = 0;
            writeIndex = 0;
            bufferedBytes = 0;
            highWatermarkBytes = 0;
            totalWrittenBytes.set(0);
            totalReadBytes.set(0);
            overflowCount.set(0);
            overflowDroppedBytes.set(0);
            contentionDroppedBytes.set(0);
            underflowCount.set(0);
        } finally {
            lock.unlock();
        }
    }

    public int capacityBytes() {
        return capacityBytes;
    }

    public int bufferedBytes() {
        return bufferedBytes;
    }

    public PcmRingBufferMetrics metrics() {
        return new PcmRingBufferMetrics(
                capacityBytes,
                bufferedBytes,
                totalWrittenBytes.get(),
                totalReadBytes.get(),
                overflowCount.get(),
                overflowDroppedBytes.get(),
                contentionDroppedBytes.get(),
                underflowCount.get(),
                highWatermarkBytes
        );
    }

    private void copyIntoRing(byte[] source, int sourceIndex, int length) {
        int firstCopyLength = Math.min(length, capacityBytes - writeIndex);
        System.arraycopy(source, sourceIndex, data, writeIndex, firstCopyLength);
        int secondCopyLength = length - firstCopyLength;
        if(secondCopyLength > 0) {
            System.arraycopy(source, sourceIndex + firstCopyLength, data, 0, secondCopyLength);
        }
        writeIndex = advance(writeIndex, length);
    }

    private void copyFromRing(byte[] destination, int destinationIndex, int length) {
        int firstCopyLength = Math.min(length, capacityBytes - readIndex);
        System.arraycopy(data, readIndex, destination, destinationIndex, firstCopyLength);
        int secondCopyLength = length - firstCopyLength;
        if(secondCopyLength > 0) {
            System.arraycopy(data, 0, destination, destinationIndex + firstCopyLength, secondCopyLength);
        }
        readIndex = advance(readIndex, length);
    }

    private int advance(int index, int length) {
        return (index + length) % capacityBytes;
    }

    private void validateRange(byte[] array, int offset, int length) {
        Objects.requireNonNull(array, "PCM array must not be null");
        Objects.checkFromIndexSize(offset, length, array.length);
        if(offset % frameSizeBytes != 0 || length % frameSizeBytes != 0) {
            throw new IllegalArgumentException(
                    "PCM offset and length must align to " + frameSizeBytes + " bytes"
            );
        }
    }
}
