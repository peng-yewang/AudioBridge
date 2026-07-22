package io.audiobridge.desktop.application;


import io.audiobridge.desktop.network.AudioServer;
import io.audiobridge.desktop.session.SessionManager;



public class ApplicationContext {


    private AudioServer audioServer;


    private SessionManager sessionManager;



    public void initialize(){


        sessionManager =
                new SessionManager();



        audioServer =
                new AudioServer(
                        sessionManager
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
