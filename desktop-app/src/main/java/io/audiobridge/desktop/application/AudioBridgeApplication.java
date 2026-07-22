package io.audiobridge.desktop.application;


import io.audiobridge.desktop.network.AudioServer;


public class AudioBridgeApplication {


    public static void main(String[] args){


        ApplicationContext context =
                new ApplicationContext();



        context.initialize();



        context.start();


        Runtime.getRuntime()
                .addShutdownHook(
                        new Thread(
                                context::shutdown
                        )
                );


    }

}
