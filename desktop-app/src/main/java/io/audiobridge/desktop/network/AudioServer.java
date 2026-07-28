package io.audiobridge.desktop.network;


import io.audiobridge.desktop.session.SessionManager;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;

import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;


public class AudioServer {


    public static final int DEFAULT_PORT = 28766;


    private final SessionManager sessionManager;

    private final int port;


    private EventLoopGroup boss;

    private EventLoopGroup worker;

    private Channel channel;


    public AudioServer(SessionManager sessionManager){

        this(sessionManager, DEFAULT_PORT);

    }


    public AudioServer(SessionManager sessionManager, int port){

        if(sessionManager == null){

            throw new IllegalArgumentException("SessionManager must not be null");

        }

        if(port < 0 || port > 65535){

            throw new IllegalArgumentException("Port must be between 0 and 65535: " + port);

        }

        this.sessionManager = sessionManager;
        this.port = port;

    }


    public synchronized void start(){

        if(isRunning()){

            throw new IllegalStateException("AudioBridge server is already running");

        }

        EventLoopGroup newBoss = null;
        EventLoopGroup newWorker = null;
        Channel newChannel = null;

        try{

            newBoss = new NioEventLoopGroup(1);
            newWorker = new NioEventLoopGroup();

            ServerBootstrap bootstrap = new ServerBootstrap();

            bootstrap
                    .group(newBoss, newWorker)
                    .channel(NioServerSocketChannel.class)
                    .childHandler(new NettyInitializer(sessionManager));

            newChannel = bootstrap
                    .bind(port)
                    .sync()
                    .channel();

            boss = newBoss;
            worker = newWorker;
            channel = newChannel;

            System.out.println(
                    "AudioBridge server started:" + localPort()
            );

        }
        catch(InterruptedException e){

            Thread.currentThread().interrupt();
            closeResources(newChannel, newBoss, newWorker);
            throw new IllegalStateException("Interrupted while starting AudioBridge server", e);

        }
        catch(Throwable e){

            closeResources(newChannel, newBoss, newWorker);

            if(e instanceof Error error){

                throw error;

            }

            throw new IllegalStateException("Failed to start AudioBridge server on port " + port, e);

        }

    }


    public synchronized void stop(){

        Channel currentChannel = channel;
        EventLoopGroup currentBoss = boss;
        EventLoopGroup currentWorker = worker;

        channel = null;
        boss = null;
        worker = null;

        try{

            if(currentChannel != null){

                currentChannel.close().syncUninterruptibly();

            }

        }
        finally{

            try{

                sessionManager.closeAll().join();

            }
            finally{

                shutdownBoth(currentWorker, currentBoss);

            }

        }

    }


    public synchronized boolean isRunning(){

        return channel != null && channel.isActive();

    }


    public synchronized int localPort(){

        if(!isRunning()){

            throw new IllegalStateException("AudioBridge server is not running");

        }

        return ((InetSocketAddress) channel.localAddress()).getPort();

    }


    private static void closeResources(
            Channel channel,
            EventLoopGroup boss,
            EventLoopGroup worker
    ){

        if(channel != null){

            channel.close().syncUninterruptibly();

        }

        shutdownBoth(worker, boss);

    }


    private static void shutdownBoth(
            EventLoopGroup worker,
            EventLoopGroup boss
    ){

        try{

            shutdown(worker);

        }
        finally{

            shutdown(boss);

        }

    }


    private static void shutdown(EventLoopGroup group){

        if(group != null){

            group.shutdownGracefully(0, 5, TimeUnit.SECONDS)
                    .syncUninterruptibly();

        }

    }

}
