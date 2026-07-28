package io.audiobridge.desktop.application;


import io.audiobridge.desktop.network.AudioServer;


public class AudioBridgeApplication {


    public static void main(String[] args){


        ApplicationContext context =
                new ApplicationContext(
                        resolvePort(args)
                );



        context.initialize();



        Runtime.getRuntime()
                .addShutdownHook(
                        new Thread(
                                context::shutdown,
                                "AudioBridge-shutdown"
                        )
                );


        try{

            context.start();

        }
        catch(RuntimeException e){

            context.shutdown();
            throw e;

        }


    }


    static int resolvePort(String[] args){

        if(args.length == 0){

            return AudioServer.DEFAULT_PORT;

        }

        if(args.length != 1){

            throw new IllegalArgumentException(
                    "Usage: AudioBridgeApplication [port]"
            );

        }

        int port;

        try{

            port = Integer.parseInt(args[0]);

        }
        catch(NumberFormatException e){

            throw new IllegalArgumentException(
                    "Port must be an integer: " + args[0],
                    e
            );

        }

        if(port < 1 || port > 65535){

            throw new IllegalArgumentException(
                    "Port must be between 1 and 65535: " + port
            );

        }

        return port;


    }

}
