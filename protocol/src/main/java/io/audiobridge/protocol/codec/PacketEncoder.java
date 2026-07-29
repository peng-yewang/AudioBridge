package io.audiobridge.protocol.codec;


import io.audiobridge.protocol.Packet;
import io.audiobridge.protocol.PacketHeader;
import io.audiobridge.protocol.message.*;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToByteEncoder;
import io.netty.handler.codec.EncoderException;
import io.netty.handler.codec.UnsupportedMessageTypeException;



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

        int payloadLength = payloadLength(packet);

        if(header.payloadLength() != payloadLength){

            throw new EncoderException(
                    "Declared payload length "
                            + header.payloadLength()
                            + " does not match encoded payload length "
                            + payloadLength
            );

        }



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
                payloadLength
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

        } else if(packet instanceof HandshakeResponsePacket response){

            out.writeLong(response.requestSequence());
            out.writeByte(response.status().value());
            out.writeInt(response.serverSampleRate());
            out.writeByte(response.serverChannels());
            out.writeByte(response.serverBitDepth());


        } else if(packet instanceof ControlPacket control){


            out.writeByte(
                    control.command().value()
            );


        } else if(packet instanceof HeartbeatPacket){


            // No payload


        }


    }


    private static int payloadLength(Packet packet){

        if(packet instanceof AudioPacket audio){

            return 11 + audio.pcmData().length;

        }

        if(packet instanceof HandshakePacket){

            return 6;

        }

        if(packet instanceof HandshakeResponsePacket){

            return 15;

        }

        if(packet instanceof ControlPacket){

            return 1;

        }

        if(packet instanceof HeartbeatPacket){

            return 0;

        }

        throw new UnsupportedMessageTypeException(packet);

    }


}
