package io.audiobridge.protocol.codec;


import io.audiobridge.protocol.PacketHeader;
import io.audiobridge.protocol.PacketType;
import io.audiobridge.protocol.message.*;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;

import java.util.List;



public class PacketDecoder 
        extends ByteToMessageDecoder {


    private static final int HEADER_SIZE = 24;



    @Override
    protected void decode(
            ChannelHandlerContext ctx,
            ByteBuf in,
            List<Object> out
    ){


        if(in.readableBytes() < HEADER_SIZE){

            return;

        }


        in.markReaderIndex();


        short magic = in.readShort();

        if(magic != PacketHeader.MAGIC){

            in.resetReaderIndex();

            throw new IllegalArgumentException(
                    "Invalid magic: " + Integer.toHexString(magic & 0xFFFF)
            );

        }


        byte version = in.readByte();

        byte typeVal = in.readByte();

        long sequence = in.readLong();

        long timestamp = in.readLong();

        int payloadLength = in.readInt();


        if(in.readableBytes() < payloadLength){

            in.resetReaderIndex();

            return;

        }


        PacketType type = PacketType.from(typeVal);


        switch(type){

            case AUDIO -> {

                int sampleRate = in.readInt();

                byte channels = in.readByte();

                short frameDuration = in.readShort();

                int pcmLength = in.readInt();

                byte[] pcmData = new byte[pcmLength];

                in.readBytes(pcmData);


                out.add(new AudioPacket(
                        sequence,
                        timestamp,
                        sampleRate,
                        channels,
                        frameDuration,
                        pcmData
                ));

            }


            case HANDSHAKE -> {

                int sampleRate = in.readInt();

                byte channels = in.readByte();

                byte bitDepth = in.readByte();


                out.add(new HandshakePacket(
                        sequence,
                        timestamp,
                        sampleRate,
                        channels,
                        bitDepth
                ));

            }


            case CONTROL -> {

                byte cmdVal = in.readByte();

                ControlPacket.ControlCommand command = null;

                for(ControlPacket.ControlCommand cmd : ControlPacket.ControlCommand.values()){

                    if(cmd.value() == cmdVal){

                        command = cmd;

                        break;

                    }

                }


                out.add(new ControlPacket(
                        sequence,
                        timestamp,
                        command
                ));

            }


            case HEARTBEAT -> {

                out.add(new HeartbeatPacket(
                        sequence,
                        timestamp
                ));

            }


            default -> {

                in.skipBytes(payloadLength);

            }

        }


    }


}
