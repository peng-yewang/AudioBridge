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
    ) throws Exception{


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

        super.channelActive(ctx);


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
    ) throws Exception{


        sessionManager.remove(
                sessionId
        );

        super.channelInactive(ctx);

    }


    @Override
    public void exceptionCaught(
            ChannelHandlerContext ctx,
            Throwable cause
    ){

        System.err.println(
                "Closing client after pipeline failure: "
                        + cause.getMessage()
        );

        ctx.close();


    }

}
