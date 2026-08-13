package io.audiobridge.protocol.codec;

import io.audiobridge.protocol.Packet;
import io.audiobridge.protocol.message.HandshakePacket;
import io.audiobridge.protocol.message.HandshakeResponsePacket;
import io.audiobridge.protocol.message.HandshakeResponseStatus;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.HexFormat;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class HandshakeGoldenVectorTest {
    private static final Set<String> REFERENCED_VECTOR_KEYS = Set.of(
            "request.valid",
            "response.accepted",
            "response.unsupported_audio_format",
            "response.invalid_state",
            "response.server_error"
    );

    @Test
    void everyLiteralHandshakeVectorHasExplicitCoverage() throws IOException {
        Properties vectors = loadVectors();

        assertEquals(vectors.stringPropertyNames(), REFERENCED_VECTOR_KEYS);
    }

    @Test
    void validRequestMatchesLiteralBytesInBothCodecDirections() throws IOException {
        byte[] expected = vector("request.valid");
        HandshakePacket decoded = assertInstanceOf(HandshakePacket.class, decode(expected));

        assertEquals(0x0102030405060708L, decoded.header().sequence());
        assertEquals(0x1112131415161718L, decoded.header().timestamp());
        assertEquals(48_000, decoded.sampleRate());
        assertEquals((byte) 2, decoded.channels());
        assertEquals((byte) 16, decoded.bitDepth());

        assertArrayEquals(expected, encodeBytes(new HandshakePacket(
                0x0102030405060708L,
                0x1112131415161718L,
                48_000,
                (byte) 2,
                (byte) 16
        )));
    }

    @Test
    void acceptedResponseMatchesLiteralBytesInBothCodecDirections() throws IOException {
        assertResponseVector("response.accepted", HandshakeResponseStatus.ACCEPTED);
    }

    @Test
    void unsupportedAudioFormatResponseMatchesLiteralBytesInBothCodecDirections() throws IOException {
        assertResponseVector(
                "response.unsupported_audio_format",
                HandshakeResponseStatus.UNSUPPORTED_AUDIO_FORMAT
        );
    }

    @Test
    void invalidStateResponseMatchesLiteralBytesInBothCodecDirections() throws IOException {
        assertResponseVector("response.invalid_state", HandshakeResponseStatus.INVALID_STATE);
    }

    @Test
    void serverErrorResponseMatchesLiteralBytesInBothCodecDirections() throws IOException {
        assertResponseVector("response.server_error", HandshakeResponseStatus.SERVER_ERROR);
    }

    private static void assertResponseVector(
            String key,
            HandshakeResponseStatus status
    ) throws IOException {
        byte[] expected = vector(key);
        HandshakeResponsePacket decoded = assertInstanceOf(
                HandshakeResponsePacket.class,
                decode(expected)
        );

        assertEquals(0x2122232425262728L, decoded.header().sequence());
        assertEquals(0x3132333435363738L, decoded.header().timestamp());
        assertEquals(0x0102030405060708L, decoded.requestSequence());
        assertEquals(status, decoded.status());
        assertEquals(48_000, decoded.serverSampleRate());
        assertEquals((byte) 2, decoded.serverChannels());
        assertEquals((byte) 16, decoded.serverBitDepth());

        assertArrayEquals(expected, encodeBytes(new HandshakeResponsePacket(
                0x2122232425262728L,
                0x3132333435363738L,
                0x0102030405060708L,
                status,
                48_000,
                (byte) 2,
                (byte) 16
        )));
    }

    private static byte[] vector(String key) throws IOException {
        String literal = loadVectors().getProperty(key);
        assertNotNull(literal, "Missing golden vector: " + key);
        return HexFormat.of().parseHex(literal);
    }

    private static Packet decode(byte[] bytes) {
        ByteBuffer source = ByteBuffer.wrap(bytes);
        Packet packet = new PacketCodec().decodeNext(source);
        assertNotNull(packet);
        assertFalse(source.hasRemaining());
        return packet;
    }

    private static byte[] encodeBytes(Packet packet) {
        PacketCodec codec = new PacketCodec();
        ByteBuffer destination = ByteBuffer.allocate(codec.encodedLength(packet));
        codec.encode(packet, destination);
        return destination.array();
    }

    private static Properties loadVectors() throws IOException {
        Properties vectors = new Properties();
        try (InputStream stream = HandshakeGoldenVectorTest.class.getResourceAsStream(
                "/golden/handshake-v1.properties"
        )) {
            assertNotNull(stream);
            vectors.load(stream);
        }
        return vectors;
    }
}
