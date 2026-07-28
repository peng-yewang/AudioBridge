package io.audiobridge.desktop.handler;

import io.audiobridge.desktop.session.SessionException;
import io.audiobridge.desktop.session.SessionManager;
import io.audiobridge.protocol.Packet;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;

public final class AudioChannelHandler extends SimpleChannelInboundHandler<Packet> {
    private static final System.Logger LOGGER =
            System.getLogger(AudioChannelHandler.class.getName());

    private final SessionManager sessionManager;

    public AudioChannelHandler(SessionManager sessionManager) {
        this.sessionManager = sessionManager;
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) throws Exception {
        sessionManager.open(ctx.channel());
        LOGGER.log(
                System.Logger.Level.INFO,
                "Client connected: {0}",
                ctx.channel().id().asLongText()
        );
        super.channelActive(ctx);
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, Packet packet) {
        try {
            sessionManager.route(ctx.channel().id(), packet);
        } catch(SessionException e) {
            LOGGER.log(
                    System.Logger.Level.WARNING,
                    "Closing client {0} after session rejection: {1}",
                    ctx.channel().id().asLongText(),
                    e.getMessage()
            );
            ctx.close();
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        sessionManager.channelInactive(ctx.channel().id());
        super.channelInactive(ctx);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        sessionManager.fail(ctx.channel().id(), cause);
        LOGGER.log(
                System.Logger.Level.ERROR,
                "Closing client " + ctx.channel().id().asLongText()
                        + " after pipeline failure",
                cause
        );
        ctx.close();
    }
}
