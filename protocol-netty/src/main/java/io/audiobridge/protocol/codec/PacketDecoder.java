package io.audiobridge.protocol.codec;

import io.audiobridge.protocol.Packet;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.CorruptedFrameException;

import java.nio.ByteBuffer;
import java.util.List;

public class PacketDecoder extends ByteToMessageDecoder {

    private final PacketCodec codec = new PacketCodec();

    @Override
    protected void decode(ChannelHandlerContext context, ByteBuf in, List<Object> out) {
        ByteBuffer source = in.nioBuffer(in.readerIndex(), in.readableBytes());
        Packet packet;
        try {
            packet = codec.decodeNext(source);
        } catch (ProtocolCodecException exception) {
            throw new CorruptedFrameException(exception.getMessage(), exception);
        }

        if (packet == null) {
            return;
        }

        in.skipBytes(source.position());
        out.add(packet);
    }
}
