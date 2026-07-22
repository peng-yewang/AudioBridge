package io.audiobridge.protocol.message;


import io.audiobridge.protocol.*;


public class HandshakePacket 
        implements Packet {


    private final PacketHeader header;


    private final int sampleRate;


    private final byte channels;


    private final byte bitDepth;



    public HandshakePacket(
            long sequence,
            long timestamp,
            int sampleRate,
            byte channels,
            byte bitDepth
    ){


        this.sampleRate = sampleRate;

        this.channels = channels;

        this.bitDepth = bitDepth;


        this.header =
                new PacketHeader(
                        PacketType.HANDSHAKE,
                        sequence,
                        timestamp,
                        6
                );

    }



    @Override
    public PacketHeader header(){

        return header;

    }


    public int sampleRate(){

        return sampleRate;

    }


    public byte channels(){

        return channels;

    }


    public byte bitDepth(){

        return bitDepth;

    }

}
