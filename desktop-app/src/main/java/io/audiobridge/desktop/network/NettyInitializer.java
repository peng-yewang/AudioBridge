package io.audiobridge.desktop.network;


import io.audiobridge.desktop.handler.AudioChannelHandler;
import io.audiobridge.desktop.session.SessionManager;

import io.audiobridge.protocol.codec.PacketDecoder;
import io.audiobridge.protocol.codec.PacketEncoder;


import io.netty.channel.ChannelInitializer;
import io.netty.channel.socket.SocketChannel;



public class NettyInitializer
        extends ChannelInitializer<SocketChannel>{



    private final SessionManager sessionManager;



    public NettyInitializer(
            SessionManager sessionManager
    ){

        this.sessionManager =
                sessionManager;

    }





    @Override
    protected void initChannel(
            SocketChannel channel
    ){


        channel.pipeline()


                .addLast(
                        new PacketDecoder()
                )


                .addLast(
                        new PacketEncoder()
                )


                .addLast(
                        new AudioChannelHandler(
                                sessionManager
                        )
                );


    }


}
