package io.audiobridge.protocol;


public class PacketHeader {


    public static final short MAGIC =
            (short)0xAB55;


    public static final byte VERSION =
            1;


    private short magic;


    private byte version;


    private PacketType type;


    private long sequence;


    private long timestamp;


    private int payloadLength;



    public PacketHeader(
            PacketType type,
            long sequence,
            long timestamp,
            int payloadLength
    ){

        this.magic = MAGIC;

        this.version = VERSION;

        this.type = type;

        this.sequence = sequence;

        this.timestamp = timestamp;

        this.payloadLength = payloadLength;

    }



    public short magic(){

        return magic;

    }


    public byte version(){

        return version;

    }


    public PacketType type(){

        return type;

    }


    public long sequence(){

        return sequence;

    }


    public long timestamp(){

        return timestamp;

    }


    public int payloadLength(){

        return payloadLength;

    }


}
