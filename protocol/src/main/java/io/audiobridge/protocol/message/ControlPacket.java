package io.audiobridge.protocol.message;


import io.audiobridge.protocol.*;


public class ControlPacket
        implements Packet {


    private final PacketHeader header;


    private final ControlCommand command;



    public ControlPacket(
            long sequence,
            long timestamp,
            ControlCommand command
    ){

        this.command = command;


        this.header =
                new PacketHeader(
                        PacketType.CONTROL,
                        sequence,
                        timestamp,
                        1
                );

    }



    public ControlCommand command(){

        return command;

    }


    @Override
    public PacketHeader header(){

        return header;

    }



    public enum ControlCommand {


        START(1),

        STOP(2),

        PAUSE(3),

        RESUME(4);



        private final int value;


        ControlCommand(int value){

            this.value=value;

        }


        public int value(){

            return value;

        }


        public static ControlCommand from(byte value){

            for(ControlCommand command : values()){

                if(command.value == (value & 0xFF)){

                    return command;

                }

            }

            throw new IllegalArgumentException(
                    "Unknown control command: " + (value & 0xFF)
            );

        }


    }

}
