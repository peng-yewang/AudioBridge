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

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.CorruptedFrameException;

import java.util.List;


public class PacketDecoder
        extends ByteToMessageDecoder {


    @Override
    protected void decode(
            ChannelHandlerContext ctx,
            ByteBuf in,
            List<Object> out
    ){

        if(in.readableBytes() < PacketHeader.HEADER_SIZE){

            return;

        }

        int readerIndex = in.readerIndex();
        short magic = in.getShort(readerIndex);

        if(magic != PacketHeader.MAGIC){

            throw new CorruptedFrameException(
                    "Invalid magic: " + Integer.toHexString(magic & 0xFFFF)
            );

        }

        byte version = in.getByte(readerIndex + 2);

        if(version != PacketHeader.VERSION){

            throw new CorruptedFrameException(
                    "Unsupported protocol version: " + (version & 0xFF)
            );

        }

        PacketType type = packetType(in.getByte(readerIndex + 3));

        if(type == PacketType.DISCOVERY || type == PacketType.DISCONNECT){

            throw new CorruptedFrameException(
                    "Packet type is reserved but not implemented: " + type
            );

        }

        int payloadLength = in.getInt(readerIndex + 20);

        if(payloadLength < 0 || payloadLength > PacketHeader.MAX_PAYLOAD_LENGTH){

            throw new CorruptedFrameException(
                    "Invalid payload length: " + payloadLength
            );

        }

        int frameLength = PacketHeader.HEADER_SIZE + payloadLength;

        if(in.readableBytes() < frameLength){

            return;

        }

        in.skipBytes(4);
        long sequence = in.readLong();
        long timestamp = in.readLong();
        in.skipBytes(4);

        ByteBuf payload = in.readSlice(payloadLength);
        Packet packet = decodePayload(type, sequence, timestamp, payload);

        if(payload.isReadable()){

            throw new CorruptedFrameException(
                    "Unread payload bytes for " + type + ": " + payload.readableBytes()
            );

        }

        out.add(packet);

    }


    private static Packet decodePayload(
            PacketType type,
            long sequence,
            long timestamp,
            ByteBuf payload
    ){

        return switch(type){

            case AUDIO -> decodeAudio(sequence, timestamp, payload);

            case HANDSHAKE -> {

                requireLength(type, payload, 6);

                yield new HandshakePacket(
                        sequence,
                        timestamp,
                        payload.readInt(),
                        payload.readByte(),
                        payload.readByte()
                );

            }

            case HANDSHAKE_RESPONSE -> {

                requireLength(type, payload, 15);
                long requestSequence = payload.readLong();
                byte statusValue = payload.readByte();
                HandshakeResponseStatus status;
                try {
                    status = HandshakeResponseStatus.from(statusValue);
                } catch(IllegalArgumentException e) {
                    throw new CorruptedFrameException(e.getMessage(), e);
                }
                int serverSampleRate = payload.readInt();
                byte serverChannels = payload.readByte();
                byte serverBitDepth = payload.readByte();
                try {
                    yield new HandshakeResponsePacket(
                            sequence,
                            timestamp,
                            requestSequence,
                            status,
                            serverSampleRate,
                            serverChannels,
                            serverBitDepth
                    );
                } catch(IllegalArgumentException e) {
                    throw new CorruptedFrameException(e.getMessage(), e);
                }

            }

            case CONTROL -> {

                requireLength(type, payload, 1);

                byte commandValue = payload.readByte();

                try{

                    yield new ControlPacket(
                            sequence,
                            timestamp,
                            ControlPacket.ControlCommand.from(commandValue)
                    );

                }
                catch(IllegalArgumentException e){

                    throw new CorruptedFrameException(e.getMessage(), e);

                }

            }

            case HEARTBEAT -> {

                requireLength(type, payload, 0);
                yield new HeartbeatPacket(sequence, timestamp);

            }

            case DISCOVERY, DISCONNECT -> throw new CorruptedFrameException(
                    "Packet type is reserved but not implemented: " + type
            );

        };

    }


    private static AudioPacket decodeAudio(
            long sequence,
            long timestamp,
            ByteBuf payload
    ){

        if(payload.readableBytes() < 11){

            throw new CorruptedFrameException(
                    "AUDIO payload must contain 11 bytes of metadata"
            );

        }

        int sampleRate = payload.readInt();
        byte channels = payload.readByte();
        short frameDuration = payload.readShort();
        int pcmLength = payload.readInt();

        if(pcmLength < 0 || pcmLength != payload.readableBytes()){

            throw new CorruptedFrameException(
                    "AUDIO pcmLength "
                            + pcmLength
                            + " does not match remaining payload bytes "
                            + payload.readableBytes()
            );

        }

        byte[] pcmData = new byte[pcmLength];
        payload.readBytes(pcmData);

        return new AudioPacket(
                sequence,
                timestamp,
                sampleRate,
                channels,
                frameDuration,
                pcmData
        );

    }


    private static void requireLength(
            PacketType type,
            ByteBuf payload,
            int expectedLength
    ){

        if(payload.readableBytes() != expectedLength){

            throw new CorruptedFrameException(
                    type
                            + " payload length must be "
                            + expectedLength
                            + " bytes, but was "
                            + payload.readableBytes()
            );

        }

    }


    private static PacketType packetType(byte value){

        try{

            return PacketType.from(value);

        }
        catch(IllegalArgumentException e){

            throw new CorruptedFrameException(e.getMessage(), e);

        }

    }

}
