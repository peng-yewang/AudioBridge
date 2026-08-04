package io.audiobridge.protocol.codec;

import io.audiobridge.protocol.Packet;
import io.audiobridge.protocol.PacketHeader;
import io.audiobridge.protocol.PacketType;
import io.audiobridge.protocol.message.AudioPacket;
import io.audiobridge.protocol.message.HandshakePacket;
import io.audiobridge.protocol.message.HeartbeatPacket;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.EncoderException;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NettyPacketCodecTest {

    @Test
    void adapterBytesEqualNeutralCodecBytes() {
        AudioPacket packet = new AudioPacket(
                2L, 3L, 48_000, (byte) 2, (short) 20, new byte[3_840]
        );

        assertArrayEquals(neutralBytes(packet), nettyBytes(packet));
    }

    @Test
    void decodesBytesEqualToNeutralCodec() {
        AudioPacket expected = new AudioPacket(
                2L, 3L, 48_000, (byte) 2, (short) 20, new byte[]{1, 2, 3}
        );
        byte[] bytes = neutralBytes(expected);

        Packet neutral = new PacketCodec().decodeNext(ByteBuffer.wrap(bytes));
        Packet netty = decode(bytes);

        assertPacketEquals(neutral, netty);
    }

    @Test
    void waitsForSplitHeaderWithoutConsumingBytes() {
        byte[] bytes = neutralBytes(new HeartbeatPacket(1L, 2L));
        EmbeddedChannel channel = new EmbeddedChannel(new PacketDecoder());
        try {
            ByteBuf first = Unpooled.wrappedBuffer(bytes, 0, PacketHeader.HEADER_SIZE - 1);
            assertFalse(channel.writeInbound(first));
            assertNull(channel.readInbound());

            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(bytes, PacketHeader.HEADER_SIZE - 1, 1)));
            HeartbeatPacket decoded = channel.readInbound();
            assertEquals(1L, decoded.header().sequence());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void waitsForSplitPayloadWithoutConsumingBytes() {
        byte[] bytes = neutralBytes(new HandshakePacket(1L, 2L, 48_000, (byte) 2, (byte) 16));
        EmbeddedChannel channel = new EmbeddedChannel(new PacketDecoder());
        try {
            assertFalse(channel.writeInbound(Unpooled.wrappedBuffer(bytes, 0, bytes.length - 1)));
            assertNull(channel.readInbound());

            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(bytes, bytes.length - 1, 1)));
            HandshakePacket decoded = channel.readInbound();
            assertEquals(48_000, decoded.sampleRate());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void decodesTwoStickyFrames() {
        byte[] first = neutralBytes(new HeartbeatPacket(1L, 2L));
        byte[] second = neutralBytes(new HeartbeatPacket(3L, 4L));
        EmbeddedChannel channel = new EmbeddedChannel(new PacketDecoder());
        try {
            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(first, second)));
            assertEquals(1L, ((Packet) channel.readInbound()).header().sequence());
            assertEquals(3L, ((Packet) channel.readInbound()).header().sequence());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void translatesInvalidMagicToCorruptedFrameExceptionWithCodecCause() {
        ByteBuf frame = header((short) 0x1234, PacketType.HEARTBEAT, 0);

        CorruptedFrameException error = assertThrows(CorruptedFrameException.class, () -> decode(frame));

        assertInstanceOf(ProtocolCodecException.class, error.getCause());
    }

    @Test
    void translatesNegativePayloadLengthToCorruptedFrameExceptionWithCodecCause() {
        ByteBuf frame = header(PacketHeader.MAGIC, PacketType.HEARTBEAT, -1);

        CorruptedFrameException error = assertThrows(CorruptedFrameException.class, () -> decode(frame));

        assertInstanceOf(ProtocolCodecException.class, error.getCause());
    }

    @Test
    void translatesMalformedFixedPayloadToCorruptedFrameExceptionWithCodecCause() {
        ByteBuf frame = header(PacketHeader.MAGIC, PacketType.HANDSHAKE, 7)
                .writeInt(48_000)
                .writeByte(2)
                .writeByte(16)
                .writeByte(99);

        CorruptedFrameException error = assertThrows(CorruptedFrameException.class, () -> decode(frame));

        assertInstanceOf(ProtocolCodecException.class, error.getCause());
    }

    @Test
    void translatesEncodingFailureToEncoderExceptionWithCodecCause() {
        Packet malformed = new HeartbeatPacket(1L, 2L) {
            @Override
            public PacketHeader header() {
                return new PacketHeader(PacketType.HEARTBEAT, 1L, 2L, 1);
            }
        };
        EmbeddedChannel channel = new EmbeddedChannel(new PacketEncoder());
        try {
            EncoderException error = assertThrows(
                    EncoderException.class,
                    () -> channel.writeOutbound(malformed)
            );

            assertInstanceOf(ProtocolCodecException.class, error.getCause());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static byte[] neutralBytes(Packet packet) {
        PacketCodec codec = new PacketCodec();
        ByteBuffer bytes = ByteBuffer.allocate(codec.encodedLength(packet));
        codec.encode(packet, bytes);
        return bytes.array();
    }

    private static byte[] nettyBytes(Packet packet) {
        EmbeddedChannel channel = new EmbeddedChannel(new PacketEncoder());
        try {
            assertTrue(channel.writeOutbound(packet));
            ByteBuf encoded = channel.readOutbound();
            try {
                byte[] bytes = new byte[encoded.readableBytes()];
                encoded.readBytes(bytes);
                return bytes;
            } finally {
                encoded.release();
            }
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static Packet decode(byte[] bytes) {
        return decode(Unpooled.wrappedBuffer(bytes));
    }

    private static Packet decode(ByteBuf bytes) {
        EmbeddedChannel channel = new EmbeddedChannel(new PacketDecoder());
        try {
            assertTrue(channel.writeInbound(bytes));
            return channel.readInbound();
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static ByteBuf header(short magic, PacketType type, int payloadLength) {
        return Unpooled.buffer(PacketHeader.HEADER_SIZE)
                .writeShort(magic)
                .writeByte(PacketHeader.VERSION)
                .writeByte(type.value())
                .writeLong(1L)
                .writeLong(2L)
                .writeInt(payloadLength);
    }

    private static void assertPacketEquals(Packet expected, Packet actual) {
        assertEquals(expected.header().magic(), actual.header().magic());
        assertEquals(expected.header().version(), actual.header().version());
        assertEquals(expected.header().type(), actual.header().type());
        assertEquals(expected.header().sequence(), actual.header().sequence());
        assertEquals(expected.header().timestamp(), actual.header().timestamp());
        assertEquals(expected.header().payloadLength(), actual.header().payloadLength());
        AudioPacket expectedAudio = assertInstanceOf(AudioPacket.class, expected);
        AudioPacket actualAudio = assertInstanceOf(AudioPacket.class, actual);
        assertEquals(expectedAudio.sampleRate(), actualAudio.sampleRate());
        assertEquals(expectedAudio.channels(), actualAudio.channels());
        assertEquals(expectedAudio.frameDuration(), actualAudio.frameDuration());
        assertArrayEquals(expectedAudio.pcmData(), actualAudio.pcmData());
    }
}
