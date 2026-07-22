package io.audiobridge.protocol.message;


import io.audiobridge.protocol.*;


public class AudioPacket 
        implements Packet {


    private final PacketHeader header;


    private final int sampleRate;


    private final byte channels;


    private final short frameDuration;


    private final byte[] pcmData;



    public AudioPacket(
            long sequence,
            long timestamp,
            int sampleRate,
            byte channels,
            short frameDuration,
            byte[] pcmData
    ){


        this.sampleRate = sampleRate;

        this.channels = channels;

        this.frameDuration = frameDuration;

        this.pcmData = pcmData;


        this.header =
                new PacketHeader(
                        PacketType.AUDIO,
                        sequence,
                        timestamp,
                        11 + pcmData.length
                );

    }



    @Override
    public PacketHeader header(){

        return header;

    }



    public byte[] pcmData(){

        return pcmData;

    }


    public int sampleRate(){

        return sampleRate;

    }


    public byte channels(){

        return channels;

    }


    public short frameDuration(){

        return frameDuration;

    }

}
