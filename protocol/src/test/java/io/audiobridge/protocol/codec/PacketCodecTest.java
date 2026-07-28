package io.audiobridge.protocol.codec;

import io.audiobridge.protocol.Packet;
import io.audiobridge.protocol.PacketType;
import io.audiobridge.protocol.message.AudioPacket;
import io.audiobridge.protocol.message.ControlPacket;
import io.audiobridge.protocol.message.HandshakePacket;
import io.audiobridge.protocol.message.HeartbeatPacket;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PacketCodecTest {

    @Test
    void roundTripsAudioPacketWithItsCompletePayloadLength() {
        byte[] pcm = new byte[]{1, 2, 3, 4, 5, 6, 7, 8};
        AudioPacket original = new AudioPacket(
                1001L, 123456789L, 48000, (byte) 2, (short) 20, pcm
        );

        AudioPacket decoded = assertInstanceOf(AudioPacket.class, roundTrip(original));

        assertHeader(decoded, PacketType.AUDIO, 1001L, 123456789L, 11 + pcm.length);
        assertEquals(48000, decoded.sampleRate());
        assertEquals((byte) 2, decoded.channels());
        assertEquals((short) 20, decoded.frameDuration());
        assertArrayEquals(pcm, decoded.pcmData());
    }

    @Test
    void audioEncodingWritesHeaderPlusDeclaredPayloadBytes() {
        AudioPacket packet = new AudioPacket(
                1L, 2L, 48000, (byte) 2, (short) 20, new byte[3840]
        );
        EmbeddedChannel encoder = new EmbeddedChannel(new PacketEncoder());

        try {
            assertTrue(encoder.writeOutbound(packet));
            ByteBuf encoded = encoder.readOutbound();
            try {
                assertEquals(24 + 11 + 3840, encoded.readableBytes());
                assertEquals(11 + 3840, encoded.getInt(20));
            } finally {
                encoded.release();
            }
        } finally {
            encoder.finishAndReleaseAll();
        }
    }

    @Test
    void roundTripsHandshakePacket() {
        HandshakePacket original = new HandshakePacket(
                3003L, 111222333L, 48000, (byte) 2, (byte) 16
        );

        HandshakePacket decoded = assertInstanceOf(HandshakePacket.class, roundTrip(original));

        assertHeader(decoded, PacketType.HANDSHAKE, 3003L, 111222333L, 6);
        assertEquals(48000, decoded.sampleRate());
        assertEquals((byte) 2, decoded.channels());
        assertEquals((byte) 16, decoded.bitDepth());
    }

    @Test
    void roundTripsHeartbeatPacket() {
        HeartbeatPacket decoded = assertInstanceOf(
                HeartbeatPacket.class,
                roundTrip(new HeartbeatPacket(2002L, 987654321L))
        );

        assertHeader(decoded, PacketType.HEARTBEAT, 2002L, 987654321L, 0);
    }

    @Test
    void roundTripsControlPacket() {
        ControlPacket decoded = assertInstanceOf(
                ControlPacket.class,
                roundTrip(new ControlPacket(
                        4004L, 444555666L, ControlPacket.ControlCommand.START
                ))
        );

        assertHeader(decoded, PacketType.CONTROL, 4004L, 444555666L, 1);
        assertEquals(ControlPacket.ControlCommand.START, decoded.command());
    }

    @Test
    void waitsForTheRestOfAHalfPacketWithoutConsumingTheHeader() {
        ByteBuf encoded = encode(new AudioPacket(
                10L, 20L, 48000, (byte) 2, (short) 20, new byte[]{1, 2, 3, 4}
        ));
        ByteBuf firstHalf = encoded.readRetainedSlice(17);
        ByteBuf secondHalf = encoded.readRetainedSlice(encoded.readableBytes());
        encoded.release();
        EmbeddedChannel decoder = new EmbeddedChannel(new PacketDecoder());

        try {
            assertFalse(decoder.writeInbound(firstHalf));
            assertNull(decoder.readInbound());
            assertTrue(decoder.writeInbound(secondHalf));
            AudioPacket decoded = assertInstanceOf(AudioPacket.class, decoder.readInbound());
            assertEquals(10L, decoded.header().sequence());
            assertArrayEquals(new byte[]{1, 2, 3, 4}, decoded.pcmData());
        } finally {
            decoder.finishAndReleaseAll();
        }
    }

    @Test
    void decodesTwoPacketsDeliveredAsOneStickyTcpRead() {
        ByteBuf heartbeat = encode(new HeartbeatPacket(1L, 2L));
        ByteBuf control = encode(new ControlPacket(
                3L, 4L, ControlPacket.ControlCommand.PAUSE
        ));
        ByteBuf combined = Unpooled.wrappedBuffer(heartbeat, control);
        EmbeddedChannel decoder = new EmbeddedChannel(new PacketDecoder());

        try {
            assertTrue(decoder.writeInbound(combined));
            HeartbeatPacket first = assertInstanceOf(HeartbeatPacket.class, decoder.readInbound());
            ControlPacket second = assertInstanceOf(ControlPacket.class, decoder.readInbound());
            assertEquals(1L, first.header().sequence());
            assertEquals(ControlPacket.ControlCommand.PAUSE, second.command());
            assertNull(decoder.readInbound());
        } finally {
            decoder.finishAndReleaseAll();
        }
    }

    private static Packet roundTrip(Packet original) {
        ByteBuf encoded = encode(original);
        EmbeddedChannel decoder = new EmbeddedChannel(new PacketDecoder());

        try {
            assertTrue(decoder.writeInbound(encoded));
            return decoder.readInbound();
        } finally {
            decoder.finishAndReleaseAll();
        }
    }

    private static ByteBuf encode(Packet packet) {
        EmbeddedChannel encoder = new EmbeddedChannel(new PacketEncoder());
        try {
            assertTrue(encoder.writeOutbound(packet));
            return encoder.readOutbound();
        } finally {
            encoder.finishAndReleaseAll();
        }
    }

    private static void assertHeader(
            Packet packet,
            PacketType type,
            long sequence,
            long timestamp,
            int payloadLength
    ) {
        assertEquals(type, packet.header().type());
        assertEquals(sequence, packet.header().sequence());
        assertEquals(timestamp, packet.header().timestamp());
        assertEquals(payloadLength, packet.header().payloadLength());
    }
}
