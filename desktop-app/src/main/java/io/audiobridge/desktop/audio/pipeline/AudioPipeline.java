package io.audiobridge.desktop.audio.pipeline;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.desktop.audio.buffer.PcmRingBuffer;
import io.audiobridge.protocol.message.AudioPacket;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

public final class AudioPipeline {
    private static final short CANONICAL_FRAME_DURATION_MS = 20;
    private static final int CANONICAL_PCM_LENGTH_BYTES = 3_840;

    private final PcmAudioFormat format;
    private final PcmRingBuffer buffer;
    private final Lock acceptLock;
    private final Lock lifecycleLock;
    private final AtomicLong acceptedPacketCount = new AtomicLong();
    private final AtomicLong rejectedPacketCount = new AtomicLong();

    private volatile boolean running;
    private volatile long lastSequence = -1;
    private volatile long lastTimestampMicros = -1;

    public AudioPipeline(PcmAudioFormat format, int capacityBytes) {
        this(format, capacityBytes, new ReentrantReadWriteLock(false));
    }

    AudioPipeline(PcmAudioFormat format, int capacityBytes, ReadWriteLock lifecycleLock) {
        this.format = Objects.requireNonNull(format, "PCM format must not be null");
        if(!PcmAudioFormat.DESKTOP_PCM.equals(format)) {
            throw new IllegalArgumentException(
                    "Unsupported Desktop PCM format: " + format
            );
        }
        this.buffer = new PcmRingBuffer(capacityBytes, format.frameSizeBytes());
        ReadWriteLock checkedLock = Objects.requireNonNull(
                lifecycleLock,
                "Lifecycle lock must not be null"
        );
        acceptLock = checkedLock.readLock();
        this.lifecycleLock = checkedLock.writeLock();
    }

    public void start() {
        lifecycleLock.lock();
        try {
            running = true;
        } finally {
            lifecycleLock.unlock();
        }
    }

    public void accept(AudioPacket packet) {
        if(!acceptLock.tryLock()) {
            rejectedPacketCount.incrementAndGet();
            throw new IllegalStateException("Audio pipeline lifecycle is changing");
        }
        try {
            if(!running) {
                rejectedPacketCount.incrementAndGet();
                throw new IllegalStateException("Audio pipeline is not running");
            }
            try {
                validate(packet);
            } catch(RuntimeException e) {
                rejectedPacketCount.incrementAndGet();
                throw e;
            }

            buffer.write(packet.pcmData(), 0, packet.pcmData().length);
            acceptedPacketCount.incrementAndGet();
            lastSequence = packet.header().sequence();
            lastTimestampMicros = packet.header().timestamp();
        } finally {
            acceptLock.unlock();
        }
    }

    public int read(byte[] destination, int offset, int length) {
        return buffer.read(destination, offset, length);
    }

    public PcmAudioFormat format() {
        return format;
    }

    public int capacityBytes() {
        return buffer.capacityBytes();
    }

    public int bufferedBytes() {
        return buffer.bufferedBytes();
    }

    public void stop() {
        lifecycleLock.lock();
        try {
            running = false;
        } finally {
            lifecycleLock.unlock();
        }
    }

    public void reset() {
        lifecycleLock.lock();
        try {
            running = false;
            buffer.clear();
            acceptedPacketCount.set(0);
            rejectedPacketCount.set(0);
            lastSequence = -1;
            lastTimestampMicros = -1;
        } finally {
            lifecycleLock.unlock();
        }
    }

    public AudioPipelineMetrics metrics() {
        return new AudioPipelineMetrics(
                running,
                acceptedPacketCount.get(),
                rejectedPacketCount.get(),
                lastSequence,
                lastTimestampMicros,
                buffer.metrics()
        );
    }

    private void validate(AudioPacket packet) {
        Objects.requireNonNull(packet, "Audio packet must not be null");
        if(packet.sampleRate() != format.sampleRate()) {
            throw new IllegalArgumentException(
                    "Unsupported sample rate: " + packet.sampleRate()
            );
        }
        int channels = Byte.toUnsignedInt(packet.channels());
        if(channels != format.channels()) {
            throw new IllegalArgumentException("Unsupported channel count: " + channels);
        }
        if(packet.frameDuration() != CANONICAL_FRAME_DURATION_MS) {
            throw new IllegalArgumentException(
                    "Frame duration must be exactly 20 ms: " + packet.frameDuration()
            );
        }
        int pcmLength = packet.pcmData().length;
        if(pcmLength != CANONICAL_PCM_LENGTH_BYTES) {
            throw new IllegalArgumentException(
                    "PCM length must be exactly 3840 bytes: " + pcmLength
            );
        }
    }
}
