package io.audiobridge.protocol;


public enum PacketType {


    DISCOVERY((byte)0x01),

    HANDSHAKE((byte)0x02),

    AUDIO((byte)0x03),

    HEARTBEAT((byte)0x04),

    CONTROL((byte)0x05),

    DISCONNECT((byte)0x06),

    HANDSHAKE_RESPONSE((byte)0x07);


    private final byte value;


    PacketType(byte value){

        this.value = value;

    }


    public byte value(){

        return value;

    }


    public static PacketType from(byte value){


        for(PacketType type: values()){

            if(type.value == value){

                return type;

            }

        }


        throw new IllegalArgumentException(
                "Unknown packet type: "
                        + value
        );

    }

}
