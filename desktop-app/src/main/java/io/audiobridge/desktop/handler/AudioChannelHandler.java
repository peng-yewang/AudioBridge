package io.audiobridge.desktop.handler;


import io.audiobridge.desktop.session.SessionManager;

import io.audiobridge.protocol.Packet;


import io.netty.channel.ChannelHandlerContext;

import io.netty.channel.SimpleChannelInboundHandler;



import java.util.UUID;



public class AudioChannelHandler
        extends SimpleChannelInboundHandler<Packet>{



    private final SessionManager sessionManager;


    private String sessionId;




    public AudioChannelHandler(
            SessionManager sessionManager
    ){

        this.sessionManager =
                sessionManager;

    }





    @Override
    public void channelActive(
            ChannelHandlerContext ctx
    ){


        sessionId =
                UUID.randomUUID()
                        .toString();



        sessionManager.add(
                sessionId,
                ctx.channel()
        );


        System.out.println(
                "Client connected:"
                        + sessionId
        );


    }





    @Override
    protected void channelRead0(
            ChannelHandlerContext ctx,
            Packet packet
    ){


        System.out.println(
                "Receive packet:"
                        +
                packet.header().type()
        );


    }





    @Override
    public void channelInactive(
            ChannelHandlerContext ctx
    ){


        sessionManager.remove(
                sessionId
        );


    }

}
