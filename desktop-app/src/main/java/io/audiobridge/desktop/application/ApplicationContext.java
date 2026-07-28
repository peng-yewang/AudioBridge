package io.audiobridge.desktop.application;


import io.audiobridge.desktop.network.AudioServer;
import io.audiobridge.desktop.session.SessionManager;



public class ApplicationContext {

    private final int port;


    private AudioServer audioServer;


    private SessionManager sessionManager;


    public ApplicationContext(){

        this(AudioServer.DEFAULT_PORT);

    }


    public ApplicationContext(int port){

        this.port = port;

    }



    public void initialize(){


        sessionManager =
                new SessionManager();



        audioServer =
                new AudioServer(
                        sessionManager,
                        port
                );


    }





    public void start(){


        audioServer.start();


    }





    public void shutdown(){


        if(audioServer != null){

            audioServer.stop();

        }


    }


}
