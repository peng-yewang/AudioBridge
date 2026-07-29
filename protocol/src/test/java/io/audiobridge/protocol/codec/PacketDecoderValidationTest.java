package io.audiobridge.protocol.codec;

import io.audiobridge.protocol.PacketHeader;
import io.audiobridge.protocol.PacketType;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

class PacketDecoderValidationTest {

    @Test
    void rejectsInvalidMagic() {
        ByteBuf frame = header((short) 0x1234, PacketHeader.VERSION, PacketType.HEARTBEAT, 0);

        assertCorrupted(frame);
    }

    @Test
    void rejectsUnsupportedVersion() {
        ByteBuf frame = header(PacketHeader.MAGIC, (byte) 2, PacketType.HEARTBEAT, 0);

        assertCorrupted(frame);
    }

    @Test
    void rejectsNegativePayloadLengthBeforeWaitingForPayload() {
        ByteBuf frame = header(PacketHeader.MAGIC, PacketHeader.VERSION, PacketType.HEARTBEAT, -1);

        assertCorrupted(frame);
    }

    @Test
    void rejectsFrameLargerThan64KiBBeforeWaitingForPayload() {
        ByteBuf frame = header(PacketHeader.MAGIC, PacketHeader.VERSION, PacketType.AUDIO, 65513);

        assertCorrupted(frame);
    }

    @Test
    void rejectsFixedLengthPayloadWithTrailingBytes() {
        ByteBuf frame = header(PacketHeader.MAGIC, PacketHeader.VERSION, PacketType.HANDSHAKE, 7)
                .writeInt(48000)
                .writeByte(2)
                .writeByte(16)
                .writeByte(99);

        assertCorrupted(frame);
    }

    @Test
    void rejectsHandshakeResponseWithWrongFixedLength() {
        ByteBuf tooShort = header(
                PacketHeader.MAGIC,
                PacketHeader.VERSION,
                PacketType.HANDSHAKE_RESPONSE,
                14
        ).writeZero(14);
        assertCorrupted(tooShort);

        ByteBuf tooLong = header(
                PacketHeader.MAGIC,
                PacketHeader.VERSION,
                PacketType.HANDSHAKE_RESPONSE,
                16
        ).writeZero(16);
        assertCorrupted(tooLong);
    }

    @Test
    void rejectsUnknownHandshakeResponseStatus() {
        ByteBuf frame = header(
                PacketHeader.MAGIC,
                PacketHeader.VERSION,
                PacketType.HANDSHAKE_RESPONSE,
                15
        ).writeLong(7L)
                .writeByte(0x7F)
                .writeInt(48_000)
                .writeByte(2)
                .writeByte(16);
        assertCorrupted(frame);
    }

    @Test
    void rejectsHandshakeResponseWithNonCanonicalAudioFormat() {
        ByteBuf frame = header(
                PacketHeader.MAGIC,
                PacketHeader.VERSION,
                PacketType.HANDSHAKE_RESPONSE,
                15
        ).writeLong(7L)
                .writeByte(0)
                .writeInt(44_100)
                .writeByte(2)
                .writeByte(16);
        assertCorrupted(frame);
    }

    @Test
    void rejectsAudioPcmLengthThatDoesNotMatchRemainingPayload() {
        ByteBuf frame = header(PacketHeader.MAGIC, PacketHeader.VERSION, PacketType.AUDIO, 14)
                .writeInt(48000)
                .writeByte(2)
                .writeShort(20)
                .writeInt(1)
                .writeBytes(new byte[]{1, 2, 3});

        assertCorrupted(frame);
    }

    @Test
    void rejectsReservedMessageTypesThatHaveNoCodecYet() {
        ByteBuf frame = header(PacketHeader.MAGIC, PacketHeader.VERSION, PacketType.DISCOVERY, 0);

        assertCorrupted(frame);
    }

    private static ByteBuf header(short magic, byte version, PacketType type, int payloadLength) {
        return Unpooled.buffer(24)
                .writeShort(magic)
                .writeByte(version)
                .writeByte(type.value())
                .writeLong(1L)
                .writeLong(2L)
                .writeInt(payloadLength);
    }

    private static void assertCorrupted(ByteBuf frame) {
        EmbeddedChannel decoder = new EmbeddedChannel(new PacketDecoder());
        try {
            assertThrows(CorruptedFrameException.class, () -> decoder.writeInbound(frame));
        } finally {
            if(decoder.pipeline().get(PacketDecoder.class) != null) {
                decoder.pipeline().remove(PacketDecoder.class);
            }
            decoder.finishAndReleaseAll();
        }
    }
}
