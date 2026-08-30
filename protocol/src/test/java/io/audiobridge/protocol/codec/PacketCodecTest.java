package io.audiobridge.protocol.codec;

import io.audiobridge.protocol.Packet;
import io.audiobridge.protocol.PacketHeader;
import io.audiobridge.protocol.PacketType;
import io.audiobridge.protocol.message.AudioPacket;
import io.audiobridge.protocol.message.ControlPacket;
import io.audiobridge.protocol.message.HandshakePacket;
import io.audiobridge.protocol.message.HandshakeResponsePacket;
import io.audiobridge.protocol.message.HandshakeResponseStatus;
import io.audiobridge.protocol.message.HeartbeatPacket;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PacketCodecTest {

    @Test
    void waitsForCompleteFrameWithoutConsumingPartialInput() {
        PacketCodec codec = new PacketCodec();
        ByteBuffer complete = ByteBuffer.allocate(39);
        codec.encode(acceptedResponse(11L, 12L, 7L), complete);
        complete.flip();
        complete.limit(23);
        int originalPosition = complete.position();

        assertNull(codec.decodeNext(complete));
        assertEquals(originalPosition, complete.position());
    }

    @Test
    void decodesTwoStickyFramesOneAtATime() {
        PacketCodec codec = new PacketCodec();
        ByteBuffer bytes = ByteBuffer.allocate(48);
        codec.encode(new HeartbeatPacket(1L, 2L), bytes);
        codec.encode(new HeartbeatPacket(3L, 4L), bytes);
        bytes.flip();

        assertEquals(1L, codec.decodeNext(bytes).header().sequence());
        assertEquals(3L, codec.decodeNext(bytes).header().sequence());
        assertFalse(bytes.hasRemaining());
    }

    @Test
    void roundTripsEveryImplementedPacket() {
        PacketCodec codec = new PacketCodec();
        assertAudio(codec, new AudioPacket(1L, 2L, 48_000, (byte) 2, (short) 20, new byte[]{1, 2, 3, 4}));
        assertHandshake(codec, new HandshakePacket(3L, 4L, 48_000, (byte) 2, (byte) 16));
        assertResponse(codec, acceptedResponse(5L, 6L, 7L), HandshakeResponseStatus.ACCEPTED);
        assertHeader(assertInstanceOf(HeartbeatPacket.class, roundTrip(codec, new HeartbeatPacket(8L, 9L))),
                PacketType.HEARTBEAT, 8L, 9L, 0);
        ControlPacket control = assertInstanceOf(
                ControlPacket.class, roundTrip(codec, new ControlPacket(10L, 11L, ControlPacket.ControlCommand.PAUSE))
        );
        assertHeader(control, PacketType.CONTROL, 10L, 11L, 1);
        assertEquals(ControlPacket.ControlCommand.PAUSE, control.command());
    }

    @Test
    void roundTripsEveryHandshakeResponseStatus() {
        PacketCodec codec = new PacketCodec();
        for (HandshakeResponseStatus status : HandshakeResponseStatus.values()) {
            assertResponse(codec, new HandshakeResponsePacket(21L, 22L, 23L, status, 48_000, (byte) 2, (byte) 16), status);
        }
    }

    @Test
    void decodesByteByByteFragmentsUsingCompactAndFlip() {
        PacketCodec codec = new PacketCodec();
        ByteBuffer encoded = encoded(codec, new ControlPacket(44L, 55L, ControlPacket.ControlCommand.RESUME));
        ByteBuffer incoming = ByteBuffer.allocate(encoded.remaining());
        Packet decoded = null;

        while (encoded.hasRemaining()) {
            incoming.put(encoded.get());
            incoming.flip();
            Packet next = codec.decodeNext(incoming);
            if (next != null) {
                decoded = next;
            }
            incoming.compact();
        }

        ControlPacket control = assertInstanceOf(ControlPacket.class, decoded);
        assertEquals(44L, control.header().sequence());
        assertEquals(ControlPacket.ControlCommand.RESUME, control.command());
    }

    @Test
    void rejectsInvalidHeaderValues() {
        assertInvalid(frame((short) 0x1234, PacketHeader.VERSION, PacketType.HEARTBEAT.value(), 0));
        assertInvalid(frame(PacketHeader.MAGIC, (byte) 2, PacketType.HEARTBEAT.value(), 0));
        assertInvalid(frame(PacketHeader.MAGIC, PacketHeader.VERSION, (byte) 0x7F, 0));
        assertInvalid(frame(PacketHeader.MAGIC, PacketHeader.VERSION, PacketType.DISCOVERY.value(), 0));
        assertInvalid(frame(PacketHeader.MAGIC, PacketHeader.VERSION, PacketType.DISCONNECT.value(), 0));
        assertInvalid(frame(PacketHeader.MAGIC, PacketHeader.VERSION, PacketType.HEARTBEAT.value(), -1));
        assertInvalid(frame(PacketHeader.MAGIC, PacketHeader.VERSION, PacketType.HEARTBEAT.value(), PacketHeader.MAX_PAYLOAD_LENGTH + 1));
    }

    @Test
    void rejectsAudioPayloadWithMetadataShorterThanElevenBytes() {
        ByteBuffer bytes = frame(PacketHeader.MAGIC, PacketHeader.VERSION, PacketType.AUDIO.value(), 10);
        bytes.position(PacketHeader.HEADER_SIZE + 10);
        assertInvalid(bytes);
    }

    @Test
    void rejectsAudioPayloadWithMismatchedPcmLength() {
        ByteBuffer bytes = frame(PacketHeader.MAGIC, PacketHeader.VERSION, PacketType.AUDIO.value(), 11);
        bytes.position(PacketHeader.HEADER_SIZE);
        bytes.putInt(48_000).put((byte) 2).putShort((short) 20).putInt(1);
        assertInvalid(bytes);
    }

    @Test
    void rejectsUnknownControlAndHandshakeResponseStatus() {
        ByteBuffer control = frame(PacketHeader.MAGIC, PacketHeader.VERSION, PacketType.CONTROL.value(), 1);
        control.position(PacketHeader.HEADER_SIZE).put((byte) 99);
        assertInvalid(control);

        ByteBuffer response = frame(PacketHeader.MAGIC, PacketHeader.VERSION, PacketType.HANDSHAKE_RESPONSE.value(), 15);
        response.position(PacketHeader.HEADER_SIZE).putLong(3L).put((byte) 99).putInt(48_000).put((byte) 2).put((byte) 16);
        assertInvalid(response);
    }

    @Test
    void rejectsDeclaredHeaderLengthThatDiffersFromDerivedPacketLength() {
        Packet wrongLength = new HeartbeatPacket(1L, 2L) {
            @Override
            public PacketHeader header() {
                return new PacketHeader(PacketType.HEARTBEAT, 1L, 2L, 1);
            }
        };
        PacketCodec codec = new PacketCodec();
        ByteBuffer destination = ByteBuffer.allocate(25);

        assertThrows(ProtocolCodecException.class, () -> codec.encode(wrongLength, destination));
        assertEquals(0, destination.position());
    }

    @Test
    void leavesDestinationUnchangedWhenCapacityIsInsufficient() {
        PacketCodec codec = new PacketCodec();
        Packet packet = acceptedResponse(1L, 2L, 3L);
        ByteBuffer destination = ByteBuffer.allocate(codec.encodedLength(packet) - 1);
        int originalPosition = destination.position();

        assertThrows(ProtocolCodecException.class, () -> codec.encode(packet, destination));
        assertEquals(originalPosition, destination.position());
    }

    @Test
    void encodesCanonicalTwentyMillisecondAudioGoldenVector() throws IOException {
        PacketCodec codec = new PacketCodec();
        byte[] pcm = new byte[3_840];
        for (int i = 0; i < pcm.length; i++) {
            pcm[i] = (byte) i;
        }

        String expected = golden("canonical20msAudio");
        ByteBuffer encoded = ByteBuffer.allocate(codec.encodedLength(new AudioPacket(2L, 3L, 48_000, (byte) 2, (short) 20, pcm)));
        codec.encode(new AudioPacket(2L, 3L, 48_000, (byte) 2, (short) 20, pcm), encoded);

        assertEquals(expected, hex(encoded.array()));
    }

    @Test
    void usesBigEndianWireFormatRegardlessOfBufferOrder() {
        PacketCodec codec = new PacketCodec();
        ByteBuffer destination = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        codec.encode(new HeartbeatPacket(0x0102030405060708L, 0x1112131415161718L), destination);
        assertEquals("AB5501040102030405060708111213141516171800000000", hex(destination.array()));

        destination.flip();
        destination.order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0x0102030405060708L, codec.decodeNext(destination).header().sequence());
    }

    private static Packet roundTrip(PacketCodec codec, Packet packet) {
        return codec.decodeNext(encoded(codec, packet));
    }

    private static ByteBuffer encoded(PacketCodec codec, Packet packet) {
        ByteBuffer bytes = ByteBuffer.allocate(codec.encodedLength(packet));
        codec.encode(packet, bytes);
        return (ByteBuffer) bytes.flip();
    }

    private static HandshakeResponsePacket acceptedResponse(long sequence, long timestamp, long requestSequence) {
        return new HandshakeResponsePacket(sequence, timestamp, requestSequence, HandshakeResponseStatus.ACCEPTED, 48_000, (byte) 2, (byte) 16);
    }

    private static void assertAudio(PacketCodec codec, AudioPacket original) {
        AudioPacket decoded = assertInstanceOf(AudioPacket.class, roundTrip(codec, original));
        assertHeader(decoded, PacketType.AUDIO, original.header().sequence(), original.header().timestamp(), 11 + original.pcmData().length);
        assertEquals(original.sampleRate(), decoded.sampleRate());
        assertEquals(original.channels(), decoded.channels());
        assertEquals(original.frameDuration(), decoded.frameDuration());
        assertArrayEquals(original.pcmData(), decoded.pcmData());
    }

    private static void assertHandshake(PacketCodec codec, HandshakePacket original) {
        HandshakePacket decoded = assertInstanceOf(HandshakePacket.class, roundTrip(codec, original));
        assertHeader(decoded, PacketType.HANDSHAKE, original.header().sequence(), original.header().timestamp(), 6);
        assertEquals(original.sampleRate(), decoded.sampleRate());
        assertEquals(original.channels(), decoded.channels());
        assertEquals(original.bitDepth(), decoded.bitDepth());
    }

    private static void assertResponse(PacketCodec codec, HandshakeResponsePacket original, HandshakeResponseStatus status) {
        HandshakeResponsePacket decoded = assertInstanceOf(HandshakeResponsePacket.class, roundTrip(codec, original));
        assertHeader(decoded, PacketType.HANDSHAKE_RESPONSE, original.header().sequence(), original.header().timestamp(), 15);
        assertEquals(status, decoded.status());
        assertEquals(original.requestSequence(), decoded.requestSequence());
        assertEquals(original.serverSampleRate(), decoded.serverSampleRate());
        assertEquals(original.serverChannels(), decoded.serverChannels());
        assertEquals(original.serverBitDepth(), decoded.serverBitDepth());
    }

    private static void assertHeader(Packet packet, PacketType type, long sequence, long timestamp, int payloadLength) {
        assertEquals(type, packet.header().type());
        assertEquals(sequence, packet.header().sequence());
        assertEquals(timestamp, packet.header().timestamp());
        assertEquals(payloadLength, packet.header().payloadLength());
    }

    private static ByteBuffer frame(short magic, byte version, byte type, int payloadLength) {
        ByteBuffer bytes = ByteBuffer.allocate(PacketHeader.HEADER_SIZE + Math.max(payloadLength, 0));
        bytes.putShort(magic).put(version).put(type).putLong(1L).putLong(2L).putInt(payloadLength);
        return bytes;
    }

    private static void assertInvalid(ByteBuffer bytes) {
        bytes.flip();
        assertThrows(ProtocolCodecException.class, () -> new PacketCodec().decodeNext(bytes));
    }

    private static String golden(String name) throws IOException {
        Properties properties = new Properties();
        try (InputStream stream = PacketCodecTest.class.getResourceAsStream("/golden/audio-v1.properties")) {
            properties.load(stream);
        }
        return properties.getProperty(name);
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            result.append(String.format("%02X", value));
        }
        return result.toString();
    }
}
