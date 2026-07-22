package io.audiobridge.desktop.network;


import io.audiobridge.desktop.session.SessionManager;


import io.netty.bootstrap.ServerBootstrap;

import io.netty.channel.*;

import io.netty.channel.nio.NioEventLoopGroup;

import io.netty.channel.socket.nio.NioServerSocketChannel;



public class AudioServer {


    private final SessionManager sessionManager;


    private EventLoopGroup boss;


    private EventLoopGroup worker;


    private Channel channel;



    private int port = 28766;




    public AudioServer(
            SessionManager sessionManager
    ){

        this.sessionManager =
                sessionManager;

    }





    public void start(){


        boss =
                new NioEventLoopGroup(1);


        worker =
                new NioEventLoopGroup();



        try{


            ServerBootstrap bootstrap =
                    new ServerBootstrap();


            bootstrap
                    .group(
                            boss,
                            worker
                    )
                    .channel(
                            NioServerSocketChannel.class
                    )
                    .childHandler(
                            new NettyInitializer(
                                    sessionManager
                            )
                    );



            channel =
                    bootstrap
                            .bind(port)
                            .sync()
                            .channel();



            System.out.println(
                    "AudioBridge server started:"
                            + port
            );


        }
        catch(Exception e){


            throw new RuntimeException(e);


        }


    }





    public void stop(){


        if(channel != null){

            channel.close();

        }


        if(boss != null){

            boss.shutdownGracefully();

        }


        if(worker != null){

            worker.shutdownGracefully();

        }


    }


}
