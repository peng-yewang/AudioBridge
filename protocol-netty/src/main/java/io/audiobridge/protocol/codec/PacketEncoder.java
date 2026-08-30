package io.audiobridge.protocol.codec;

import io.audiobridge.protocol.Packet;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.EncoderException;
import io.netty.handler.codec.MessageToByteEncoder;

import java.nio.ByteBuffer;

public class PacketEncoder extends MessageToByteEncoder<Packet> {

    private final PacketCodec codec = new PacketCodec();

    @Override
    protected void encode(ChannelHandlerContext context, Packet packet, ByteBuf out) {
        try {
            int length = codec.encodedLength(packet);
            out.ensureWritable(length);
            ByteBuffer destination = out.nioBuffer(out.writerIndex(), length);
            codec.encode(packet, destination);
            out.writerIndex(out.writerIndex() + length);
        } catch (ProtocolCodecException exception) {
            throw new EncoderException(exception.getMessage(), exception);
        }
    }
}
