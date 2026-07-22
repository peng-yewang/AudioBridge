package io.audiobridge.protocol.codec;


import io.audiobridge.protocol.Packet;
import io.audiobridge.protocol.PacketHeader;
import io.audiobridge.protocol.message.*;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToByteEncoder;



public class PacketEncoder 
        extends MessageToByteEncoder<Packet> {



    @Override
    protected void encode(
            ChannelHandlerContext ctx,
            Packet packet,
            ByteBuf out
    ){


        PacketHeader header =
                packet.header();



        /*
         * Header (24 bytes)
         */

        out.writeShort(
                header.magic()
        );


        out.writeByte(
                header.version()
        );


        out.writeByte(
                header.type().value()
        );


        out.writeLong(
                header.sequence()
        );


        out.writeLong(
                header.timestamp()
        );


        out.writeInt(
                header.payloadLength()
        );



        /*
         * Payload
         */

        if(packet instanceof AudioPacket audio){


            out.writeInt(
                    audio.sampleRate()
            );


            out.writeByte(
                    audio.channels()
            );


            out.writeShort(
                    audio.frameDuration()
            );


            out.writeInt(
                    audio.pcmData().length
            );


            out.writeBytes(
                    audio.pcmData()
            );


        } else if(packet instanceof HandshakePacket handshake){


            out.writeInt(
                    handshake.sampleRate()
            );


            out.writeByte(
                    handshake.channels()
            );


            out.writeByte(
                    handshake.bitDepth()
            );


        } else if(packet instanceof ControlPacket control){


            out.writeByte(
                    control.command().value()
            );


        } else if(packet instanceof HeartbeatPacket){


            // No payload


        }


    }


}
