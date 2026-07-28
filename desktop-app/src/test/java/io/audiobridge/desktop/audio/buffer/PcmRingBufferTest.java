package io.audiobridge.desktop.audio.buffer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PcmRingBufferTest {

    @Test
    void exposesCapacityAndCurrentOccupancyWithoutCreatingMetrics() {
        PcmRingBuffer buffer = new PcmRingBuffer(8, 4);

        buffer.write(frame(7), 0, 4);

        assertAll(
                () -> assertEquals(8, buffer.capacityBytes()),
                () -> assertEquals(4, buffer.bufferedBytes())
        );
    }

    @Test
    void emptyReadReturnsImmediatelyAndCountsUnderflow() {
        PcmRingBuffer buffer = new PcmRingBuffer(8, 4);
        byte[] destination = filled(8, (byte) 0x55);

        assertEquals(0, buffer.read(destination, 0, 8));
        assertArrayEquals(filled(8, (byte) 0x55), destination);
        assertEquals(1, buffer.metrics().underflowCount());
        assertEquals(0, buffer.metrics().bufferedBytes());
    }

    @Test
    void writesAndReadsAlignedPcmBytes() {
        PcmRingBuffer buffer = new PcmRingBuffer(8, 4);
        byte[] source = frames(1, 2);
        byte[] destination = new byte[8];

        assertEquals(8, buffer.write(source, 0, source.length));
        assertEquals(8, buffer.read(destination, 0, destination.length));

        assertArrayEquals(source, destination);
        assertAll(
                () -> assertEquals(8, buffer.metrics().totalWrittenBytes()),
                () -> assertEquals(8, buffer.metrics().totalReadBytes()),
                () -> assertEquals(0, buffer.metrics().bufferedBytes()),
                () -> assertEquals(8, buffer.metrics().highWatermarkBytes())
        );
    }

    @Test
    void supportsReadAndWriteWraparound() {
        PcmRingBuffer buffer = new PcmRingBuffer(12, 4);
        byte[] discarded = new byte[4];

        assertEquals(8, buffer.write(frames(1, 2), 0, 8));
        assertEquals(4, buffer.read(discarded, 0, 4));
        assertArrayEquals(frame(1), discarded);
        assertEquals(8, buffer.write(frames(3, 4), 0, 8));

        byte[] destination = new byte[12];
        assertEquals(12, buffer.read(destination, 0, 12));
        assertArrayEquals(frames(2, 3, 4), destination);
    }

    @Test
    void acceptsExactlyItsFixedCapacity() {
        PcmRingBuffer buffer = new PcmRingBuffer(8, 4);

        assertEquals(8, buffer.write(frames(1, 2), 0, 8));

        assertAll(
                () -> assertEquals(8, buffer.metrics().capacityBytes()),
                () -> assertEquals(8, buffer.metrics().bufferedBytes()),
                () -> assertEquals(0, buffer.metrics().overflowCount()),
                () -> assertEquals(8, buffer.metrics().highWatermarkBytes())
        );
    }

    @Test
    void overflowDropsOldestCompleteSampleFrame() {
        PcmRingBuffer buffer = new PcmRingBuffer(8, 4);
        assertEquals(8, buffer.write(frames(1, 2), 0, 8));

        assertEquals(4, buffer.write(frame(3), 0, 4));

        byte[] destination = new byte[8];
        assertEquals(8, buffer.read(destination, 0, 8));
        assertArrayEquals(frames(2, 3), destination);
        assertAll(
                () -> assertEquals(1, buffer.metrics().overflowCount()),
                () -> assertEquals(4, buffer.metrics().overflowDroppedBytes()),
                () -> assertEquals(12, buffer.metrics().totalWrittenBytes())
        );
    }

    @Test
    void oversizedInputKeepsOnlyItsNewestAlignedSuffix() {
        PcmRingBuffer buffer = new PcmRingBuffer(8, 4);
        assertEquals(4, buffer.write(frame(9), 0, 4));

        assertEquals(8, buffer.write(frames(1, 2, 3), 0, 12));

        byte[] destination = new byte[8];
        assertEquals(8, buffer.read(destination, 0, 8));
        assertArrayEquals(frames(2, 3), destination);
        assertAll(
                () -> assertEquals(1, buffer.metrics().overflowCount()),
                () -> assertEquals(8, buffer.metrics().overflowDroppedBytes()),
                () -> assertEquals(12, buffer.metrics().totalWrittenBytes())
        );
    }

    @Test
    void underflowReturnsOnlyAvailableCompleteFrames() {
        PcmRingBuffer buffer = new PcmRingBuffer(8, 4);
        buffer.write(frame(7), 0, 4);
        byte[] destination = filled(8, (byte) 0x55);

        assertEquals(4, buffer.read(destination, 0, 8));

        assertArrayEquals(new byte[]{7, 7, 7, 7, 0x55, 0x55, 0x55, 0x55}, destination);
        assertEquals(1, buffer.metrics().underflowCount());
    }

    @Test
    void rejectsInvalidCapacityAlignmentBoundsAndNullArrays() {
        PcmRingBuffer buffer = new PcmRingBuffer(8, 4);

        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new PcmRingBuffer(0, 4)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new PcmRingBuffer(10, 4)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new PcmRingBuffer(8, 0)),
                () -> assertThrows(NullPointerException.class,
                        () -> buffer.write(null, 0, 4)),
                () -> assertThrows(NullPointerException.class,
                        () -> buffer.read(null, 0, 4)),
                () -> assertThrows(IndexOutOfBoundsException.class,
                        () -> buffer.write(new byte[8], 4, 8)),
                () -> assertThrows(IndexOutOfBoundsException.class,
                        () -> buffer.read(new byte[8], 4, 8)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> buffer.write(new byte[8], 1, 4)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> buffer.write(new byte[8], 0, 6)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> buffer.read(new byte[8], 1, 4)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> buffer.read(new byte[8], 0, 6))
        );
    }

    @Test
    void remainsCorrectAcrossManyWraparoundCycles() {
        PcmRingBuffer buffer = new PcmRingBuffer(12, 4);
        byte[] destination = new byte[4];

        for(int value = 0; value < 1_000; value++) {
            byte expected = (byte) value;
            assertEquals(4, buffer.write(frame(expected), 0, 4));
            assertEquals(4, buffer.read(destination, 0, 4));
            assertArrayEquals(frame(expected), destination);
        }

        assertEquals(4_000, buffer.metrics().totalWrittenBytes());
        assertEquals(4_000, buffer.metrics().totalReadBytes());
        assertEquals(0, buffer.metrics().overflowCount());
    }

    @Test
    void clearIsIdempotentAndResetsDataAndMetrics() {
        PcmRingBuffer buffer = new PcmRingBuffer(8, 4);
        buffer.write(frames(1, 2), 0, 8);
        buffer.read(new byte[4], 0, 4);

        buffer.clear();
        buffer.clear();

        PcmRingBufferMetrics metrics = buffer.metrics();
        assertAll(
                () -> assertEquals(8, metrics.capacityBytes()),
                () -> assertEquals(0, metrics.bufferedBytes()),
                () -> assertEquals(0, metrics.totalWrittenBytes()),
                () -> assertEquals(0, metrics.totalReadBytes()),
                () -> assertEquals(0, metrics.overflowCount()),
                () -> assertEquals(0, metrics.overflowDroppedBytes()),
                () -> assertEquals(0, metrics.contentionDroppedBytes()),
                () -> assertEquals(0, metrics.underflowCount()),
                () -> assertEquals(0, metrics.highWatermarkBytes())
        );
        assertEquals(0, buffer.read(new byte[4], 0, 4));
    }

    private static byte[] frames(int... values) {
        byte[] result = new byte[values.length * 4];
        for(int index = 0; index < values.length; index++) {
            byte value = (byte) values[index];
            for(int byteIndex = 0; byteIndex < 4; byteIndex++) {
                result[index * 4 + byteIndex] = value;
            }
        }
        return result;
    }

    private static byte[] frame(int value) {
        return frames(value);
    }

    private static byte[] filled(int length, byte value) {
        byte[] result = new byte[length];
        java.util.Arrays.fill(result, value);
        return result;
    }
}
