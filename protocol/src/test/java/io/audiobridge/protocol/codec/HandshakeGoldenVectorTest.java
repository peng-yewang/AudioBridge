package io.audiobridge.protocol.codec;

import io.audiobridge.protocol.Packet;
import io.audiobridge.protocol.message.HandshakePacket;
import io.audiobridge.protocol.message.HandshakeResponsePacket;
import io.audiobridge.protocol.message.HandshakeResponseStatus;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.HexFormat;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HandshakeGoldenVectorTest {

    @Test
    void validRequestGoldenVectorMatchesBothCodecDirections() throws Exception {
        byte[] expected = vector("request.valid");
        HandshakePacket decoded = assertInstanceOf(HandshakePacket.class, decode(expected));

        assertEquals(0x0102030405060708L, decoded.header().sequence());
        assertEquals(0x1112131415161718L, decoded.header().timestamp());
        assertEquals(48_000, decoded.sampleRate());
        assertEquals((byte) 2, decoded.channels());
        assertEquals((byte) 16, decoded.bitDepth());

        assertArrayEquals(expected, encodeBytes(new HandshakePacket(
                0x0102030405060708L, 0x1112131415161718L, 48_000, (byte) 2, (byte) 16
        )));
    }

    @Test
    void acceptedResponseGoldenVectorMatchesBothCodecDirections() throws Exception {
        assertResponseVector("response.accepted", HandshakeResponseStatus.ACCEPTED);
    }

    @Test
    void unsupportedAudioFormatResponseGoldenVectorMatchesBothCodecDirections() throws Exception {
        assertResponseVector("response.unsupported_audio_format", HandshakeResponseStatus.UNSUPPORTED_AUDIO_FORMAT);
    }

    @Test
    void invalidStateResponseGoldenVectorMatchesBothCodecDirections() throws Exception {
        assertResponseVector("response.invalid_state", HandshakeResponseStatus.INVALID_STATE);
    }

    @Test
    void serverErrorResponseGoldenVectorMatchesBothCodecDirections() throws Exception {
        assertResponseVector("response.server_error", HandshakeResponseStatus.SERVER_ERROR);
    }

    private static void assertResponseVector(String key, HandshakeResponseStatus status) throws Exception {
        byte[] expected = vector(key);
        HandshakeResponsePacket decoded = assertInstanceOf(
                HandshakeResponsePacket.class, decode(expected)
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
        Properties vectors = new Properties();
        try(InputStream stream = HandshakeGoldenVectorTest.class.getResourceAsStream(
                "/golden/handshake-v1.properties"
        )) {
            assertNotNull(stream);
            vectors.load(stream);
        }
        return HexFormat.of().parseHex(vectors.getProperty(key));
    }

    private static Packet decode(byte[] bytes) {
        EmbeddedChannel decoder = new EmbeddedChannel(new PacketDecoder());
        try {
            assertTrue(decoder.writeInbound(Unpooled.wrappedBuffer(bytes)));
            return decoder.readInbound();
        } finally {
            decoder.finishAndReleaseAll();
        }
    }

    private static byte[] encodeBytes(Packet packet) {
        EmbeddedChannel encoder = new EmbeddedChannel(new PacketEncoder());
        try {
            assertTrue(encoder.writeOutbound(packet));
            ByteBuf encoded = encoder.readOutbound();
            try {
                byte[] bytes = new byte[encoded.readableBytes()];
                encoded.readBytes(bytes);
                return bytes;
            } finally {
                encoded.release();
            }
        } finally {
            encoder.finishAndReleaseAll();
        }
    }
}
