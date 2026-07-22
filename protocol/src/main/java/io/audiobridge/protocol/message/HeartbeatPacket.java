package io.audiobridge.protocol.message;


import io.audiobridge.protocol.*;


public class HeartbeatPacket 
        implements Packet {


    private final PacketHeader header;


    public HeartbeatPacket(
            long sequence,
            long timestamp
    ){


        this.header =
                new PacketHeader(
                        PacketType.HEARTBEAT,
                        sequence,
                        timestamp,
                        0
                );

    }


    @Override
    public PacketHeader header(){

        return header;

    }

}
