package io.audiobridge.desktop.handler;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.desktop.session.HandshakeDecision;
import io.audiobridge.desktop.session.PendingHandshake;
import io.audiobridge.desktop.session.SessionManager;
import io.audiobridge.desktop.session.SessionRouteResult;
import io.audiobridge.protocol.Packet;
import io.audiobridge.protocol.message.HandshakeResponsePacket;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.SimpleChannelInboundHandler;

import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

public final class AudioChannelHandler extends SimpleChannelInboundHandler<Packet> {
    private static final System.Logger LOGGER =
            System.getLogger(AudioChannelHandler.class.getName());

    private final SessionManager sessionManager;
    private final LongSupplier timestampMicros;
    private long nextOutboundSequence = 1;

    public AudioChannelHandler(SessionManager sessionManager) {
        this(
                sessionManager,
                () -> TimeUnit.NANOSECONDS.toMicros(System.nanoTime())
        );
    }

    AudioChannelHandler(
            SessionManager sessionManager,
            LongSupplier timestampMicros
    ) {
        this.sessionManager = Objects.requireNonNull(sessionManager);
        this.timestampMicros = Objects.requireNonNull(timestampMicros);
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
            SessionRouteResult result = sessionManager.route(ctx.channel().id(), packet);
            if(result.hasHandshakeDecision()) {
                writeHandshakeResponse(ctx, result.handshakeDecision());
            } else if(result.hasPendingHandshake()) {
                observePendingHandshake(ctx, result.pendingHandshake());
            }
        } catch(Throwable failure) {
            LOGGER.log(
                    System.Logger.Level.WARNING,
                    "Closing client {0} after packet handling failure: {1}",
                    ctx.channel().id().asLongText(),
                    failure.getMessage()
            );
            failAndClose(ctx, failure);
        }
    }

    private void observePendingHandshake(
            ChannelHandlerContext ctx,
            PendingHandshake pending
    ) {
        pending.readiness().whenComplete((ignored, failure) -> {
            try {
                ctx.executor().execute(() -> completePendingHandshake(
                        ctx,
                        pending.requestSequence(),
                        failure
                ));
            } catch(RuntimeException schedulingFailure) {
                failAndClose(ctx, schedulingFailure);
            }
        });
    }

    private void completePendingHandshake(
            ChannelHandlerContext ctx,
            long requestSequence,
            Throwable failure
    ) {
        if(!ctx.channel().isActive()) {
            return;
        }
        try {
            sessionManager.completeHandshake(
                    ctx.channel().id(),
                    requestSequence,
                    failure
            ).ifPresent(decision -> writeHandshakeResponse(ctx, decision));
        } catch(Throwable completionFailure) {
            failAndClose(ctx, completionFailure);
        }
    }

    private void writeHandshakeResponse(
            ChannelHandlerContext ctx,
            HandshakeDecision decision
    ) {
        try {
            PcmAudioFormat format = PcmAudioFormat.DESKTOP_PCM;
            HandshakeResponsePacket response = new HandshakeResponsePacket(
                    nextOutboundSequence++,
                    timestampMicros.getAsLong(),
                    decision.requestSequence(),
                    decision.status(),
                    format.sampleRate(),
                    (byte) format.channels(),
                    (byte) format.bitDepth()
            );
            ChannelFuture write = ctx.writeAndFlush(response);
            if(decision.closeAfterWrite()) {
                write.addListener(ChannelFutureListener.CLOSE);
            } else {
                write.addListener(future -> {
                    if(!future.isSuccess()) {
                        failAndClose(ctx, future.cause());
                    }
                });
            }
        } catch(Throwable failure) {
            failAndClose(ctx, failure);
        }
    }

    private void failAndClose(ChannelHandlerContext ctx, Throwable failure) {
        if(sessionManager.abort(ctx.channel().id(), failure)) {
            return;
        }
        closeUnmanagedChannel(ctx);
    }

    private void closeUnmanagedChannel(ChannelHandlerContext ctx) {
        try {
            ChannelFuture close = ctx.close();
            close.addListener(future -> {
                if(!future.isSuccess()) {
                    LOGGER.log(
                            System.Logger.Level.ERROR,
                            "Unable to close client " + ctx.channel().id().asLongText(),
                            future.cause()
                    );
                }
            });
        } catch(Throwable closeFailure) {
            LOGGER.log(
                    System.Logger.Level.ERROR,
                    "Unable to close client " + ctx.channel().id().asLongText(),
                    closeFailure
            );
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        sessionManager.channelInactive(ctx.channel().id());
        super.channelInactive(ctx);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        LOGGER.log(
                System.Logger.Level.ERROR,
                "Closing client " + ctx.channel().id().asLongText()
                        + " after pipeline failure",
                cause
        );
        failAndClose(ctx, cause);
    }
}
