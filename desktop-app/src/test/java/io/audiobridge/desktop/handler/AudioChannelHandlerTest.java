package io.audiobridge.desktop.handler;

import io.audiobridge.desktop.audio.renderer.ControllableAudioRenderer;
import io.audiobridge.desktop.audio.renderer.DiscardingPcmOutput;
import io.audiobridge.desktop.audio.renderer.JitterSource;
import io.audiobridge.desktop.audio.renderer.RendererConfig;
import io.audiobridge.desktop.audio.renderer.SimulatedAudioRenderer;
import io.audiobridge.desktop.session.AudioSession;
import io.audiobridge.desktop.session.SessionManager;
import io.audiobridge.desktop.session.SessionState;
import io.audiobridge.protocol.PacketHeader;
import io.audiobridge.protocol.PacketType;
import io.audiobridge.protocol.codec.PacketDecoder;
import io.audiobridge.protocol.codec.PacketEncoder;
import io.audiobridge.protocol.message.AudioPacket;
import io.audiobridge.protocol.message.ControlPacket;
import io.audiobridge.protocol.message.HandshakePacket;
import io.audiobridge.protocol.message.HandshakeResponsePacket;
import io.audiobridge.protocol.message.HandshakeResponseStatus;
import io.audiobridge.protocol.message.HeartbeatPacket;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultChannelPromise;
import io.netty.channel.EventLoop;
import io.netty.util.concurrent.EventExecutor;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AudioChannelHandlerTest {

    @Test
    void acceptedResponseWaitsForRendererReadiness() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = pendingManager(renderer);
        EmbeddedChannel channel = channel(manager, () -> 99L);
        AudioSession session = manager.find(channel.id()).orElseThrow();

        channel.writeInbound(new HandshakePacket(41L, 42L, 48_000, (byte) 2, (byte) 16));
        channel.runPendingTasks();

        assertNull(channel.readOutbound());
        assertEquals(SessionState.NEGOTIATING, session.state());

        renderer.completeStart();
        channel.runPendingTasks();

        HandshakeResponsePacket response = assertInstanceOf(
                HandshakeResponsePacket.class,
                channel.readOutbound()
        );
        assertEquals(HandshakeResponseStatus.ACCEPTED, response.status());
        assertTrue(channel.isOpen());
        channel.close();
        renderer.completeTermination();
        channel.finishAndReleaseAll();
    }

    @Test
    void rendererReadinessFailureEmitsServerErrorThenCloses() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        EmbeddedChannel channel = channel(pendingManager(renderer));

        channel.writeInbound(handshake(48_000, 2, 16));
        channel.runPendingTasks();
        renderer.failStart(new IllegalStateException("renderer start failed"));
        channel.runPendingTasks();

        HandshakeResponsePacket response = assertInstanceOf(
                HandshakeResponsePacket.class,
                channel.readOutbound()
        );
        assertEquals(HandshakeResponseStatus.SERVER_ERROR, response.status());
        assertFalse(channel.isOpen());
        renderer.completeTermination();
        channel.finishAndReleaseAll();
    }

    @Test
    void synchronousThreadStartFailureWritesServerErrorBeforeClosing() {
        IllegalStateException startFailure = new IllegalStateException("thread start failed");
        SessionManager manager = new SessionManager((sessionId, pipeline, failureListener) ->
                new SimulatedAudioRenderer(
                        sessionId,
                        pipeline,
                        RendererConfig.stableDefault(),
                        new DiscardingPcmOutput(),
                        JitterSource.none(),
                        failureListener,
                        thread -> {
                            throw startFailure;
                        }
                )
        );
        EmbeddedChannel channel = channel(manager, () -> 99L);

        channel.writeInbound(handshake(48_000, 2, 16));
        channel.runPendingTasks();

        HandshakeResponsePacket response = assertInstanceOf(
                HandshakeResponsePacket.class,
                channel.readOutbound()
        );
        assertAll(
                () -> assertEquals(HandshakeResponseStatus.SERVER_ERROR, response.status()),
                () -> assertFalse(channel.isOpen()),
                () -> assertEquals(0, manager.size())
        );
        channel.finishAndReleaseAll();
    }

    @Test
    void duplicateHandshakeWhileReadinessIsPendingEmitsInvalidState() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        EmbeddedChannel channel = channel(pendingManager(renderer));

        channel.writeInbound(handshake(48_000, 2, 16));
        assertNull(channel.readOutbound());
        channel.writeInbound(new HandshakePacket(51L, 52L, 48_000, (byte) 2, (byte) 16));

        HandshakeResponsePacket response = assertInstanceOf(
                HandshakeResponsePacket.class,
                channel.readOutbound()
        );
        assertEquals(HandshakeResponseStatus.INVALID_STATE, response.status());
        renderer.completeStart();
        channel.runPendingTasks();
        assertNull(channel.readOutbound());
        renderer.completeTermination();
        channel.finishAndReleaseAll();
    }

    @Test
    void audioWhileReadinessIsPendingClosesTheChannelAsAProtocolFailure() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        EmbeddedChannel channel = channel(pendingManager(renderer));

        channel.writeInbound(handshake(48_000, 2, 16));
        channel.writeInbound(audio(48_000, 2, new byte[3_840]));
        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertNull(channel.readOutbound());
        renderer.completeTermination();
        channel.finishAndReleaseAll();
    }

    @Test
    void readinessCompletedOffEventLoopWaitsForTheEventLoopToWriteResponse() throws Exception {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = pendingManager(renderer);
        EmbeddedChannel channel = channel(manager);

        channel.writeInbound(handshake(48_000, 2, 16));
        CompletableFuture<Void> completed = CompletableFuture.runAsync(renderer::completeStart);
        completed.get();

        assertNull(channel.readOutbound());
        assertEquals(SessionState.NEGOTIATING, manager.find(channel.id()).orElseThrow().state());
        channel.runPendingTasks();
        assertEquals(HandshakeResponseStatus.ACCEPTED, assertInstanceOf(
                HandshakeResponsePacket.class,
                channel.readOutbound()
        ).status());
        channel.close();
        renderer.completeTermination();
        channel.finishAndReleaseAll();
    }

    @Test
    void channelCloseBeforeRendererReadinessProducesNoResponse() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        EmbeddedChannel channel = channel(pendingManager(renderer));

        channel.writeInbound(handshake(48_000, 2, 16));
        channel.close();
        renderer.completeStart();
        channel.runPendingTasks();

        assertNull(channel.readOutbound());
        renderer.completeTermination();
        channel.finishAndReleaseAll();
    }

    @Test
    void rejectedReadinessCompletionSchedulingFailsAndClosesTheSession() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = pendingManager(renderer);
        ControllableCloseChannel boundary = new ControllableCloseChannel();
        AudioSession session = manager.open(boundary.channel());
        AudioChannelHandler handler = new AudioChannelHandler(manager, () -> 99L);
        AtomicInteger responseWrites = new AtomicInteger();
        IllegalArgumentException closeFailure = new IllegalArgumentException("close failed");

        handler.channelRead0(
                rejectedSchedulingContext(boundary.channel(), responseWrites),
                handshake(48_000, 2, 16)
        );
        renderer.completeStart();
        CompletableFuture<Void> shutdown = manager.closeAll();

        assertAll(
                () -> assertEquals(SessionState.FAILED, session.state()),
                () -> assertEquals(0, manager.size()),
                () -> assertEquals(0, responseWrites.get()),
                () -> assertEquals(1, boundary.closeCount()),
                () -> assertFalse(shutdown.isDone())
        );
        renderer.completeTermination();
        assertFalse(shutdown.isDone());
        boundary.failClose(closeFailure);
        CompletionException completion = org.junit.jupiter.api.Assertions.assertThrows(
                CompletionException.class,
                shutdown::join
        );
        Throwable aggregate = completion.getCause();
        assertTrue(
                aggregate == closeFailure
                        || List.of(aggregate.getSuppressed()).contains(closeFailure)
        );
        boundary.finishAndReleaseAll();
    }

    @Test
    void validHandshakeEmitsAcceptedResponseAndSequencesDuplicateRejection() {
        SessionManager manager = simulatedManager();
        EmbeddedChannel channel = channel(manager, () -> 99L);
        AudioSession session = manager.find(channel.id()).orElseThrow();

        channel.writeInbound(new HandshakePacket(41L, 42L, 48_000, (byte) 2, (byte) 16));
        channel.runPendingTasks();

        HandshakeResponsePacket accepted = assertInstanceOf(
                HandshakeResponsePacket.class,
                channel.readOutbound()
        );
        assertEquals(1L, accepted.header().sequence());
        assertEquals(99L, accepted.header().timestamp());
        assertEquals(41L, accepted.requestSequence());
        assertEquals(HandshakeResponseStatus.ACCEPTED, accepted.status());
        assertEquals(48_000, accepted.serverSampleRate());
        assertEquals((byte) 2, accepted.serverChannels());
        assertEquals((byte) 16, accepted.serverBitDepth());
        assertTrue(channel.isOpen());
        assertEquals(SessionState.READY, session.state());

        channel.writeInbound(new HandshakePacket(51L, 52L, 48_000, (byte) 2, (byte) 16));

        HandshakeResponsePacket duplicate = assertInstanceOf(
                HandshakeResponsePacket.class,
                channel.readOutbound()
        );
        assertEquals(2L, duplicate.header().sequence());
        assertEquals(51L, duplicate.requestSequence());
        assertEquals(HandshakeResponseStatus.INVALID_STATE, duplicate.status());
        channel.finishAndReleaseAll();
    }

    @Test
    void incompatibleHandshakeEmitsCanonicalUnsupportedFormatResponse() {
        SessionManager manager = simulatedManager();
        EmbeddedChannel channel = channel(manager, () -> 99L);

        channel.writeInbound(new HandshakePacket(7L, 8L, 44_100, (byte) 2, (byte) 16));

        HandshakeResponsePacket response = assertInstanceOf(
                HandshakeResponsePacket.class,
                channel.readOutbound()
        );
        assertEquals(HandshakeResponseStatus.UNSUPPORTED_AUDIO_FORMAT, response.status());
        assertCanonicalFormat(response);
        channel.finishAndReleaseAll();
    }

    @Test
    void rendererStartFailureEmitsCanonicalServerErrorResponse() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer()
                .failStartWith(new IllegalStateException("renderer start failed"));
        SessionManager manager = manager(renderer);
        EmbeddedChannel channel = channel(manager, () -> 99L);

        channel.writeInbound(handshake(48_000, 2, 16));
        channel.runPendingTasks();

        HandshakeResponsePacket response = assertInstanceOf(
                HandshakeResponsePacket.class,
                channel.readOutbound()
        );
        assertEquals(HandshakeResponseStatus.SERVER_ERROR, response.status());
        assertCanonicalFormat(response);
        renderer.completeTermination();
        channel.finishAndReleaseAll();
    }

    @Test
    void rejectionClosesOnlyAfterResponseWriteSucceeds() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = manager(renderer);
        ControllableWriteHandler writeControl = new ControllableWriteHandler();
        EmbeddedChannel channel = new EmbeddedChannel(
                writeControl,
                new AudioChannelHandler(manager, () -> 99L)
        );
        AudioSession session = manager.find(channel.id()).orElseThrow();

        channel.writeInbound(handshake(44_100, 2, 16));

        assertEquals(HandshakeResponseStatus.UNSUPPORTED_AUDIO_FORMAT, writeControl.response().status());
        assertFalse(writeControl.promise.isDone());
        assertTrue(channel.isOpen());

        writeControl.succeed();
        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertTrue(renderer.stopCount() >= 1);
        assertFalse(session.pipeline().metrics().running());
        assertEquals(0, manager.size());
        renderer.completeTermination();
        channel.finishAndReleaseAll();
    }

    @Test
    void acceptedResponseWriteFailureFailsSessionStopsComponentsAndCloses() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = manager(renderer);
        ControllableWriteHandler writeControl = new ControllableWriteHandler();
        EmbeddedChannel channel = new EmbeddedChannel(
                writeControl,
                new AudioChannelHandler(manager, () -> 99L)
        );
        AudioSession session = manager.find(channel.id()).orElseThrow();

        channel.writeInbound(handshake(48_000, 2, 16));
        renderer.completeStart();
        channel.runPendingTasks();
        writeControl.fail(new IllegalStateException("asynchronous write failed"));
        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertEquals(SessionState.FAILED, session.state());
        assertEquals(1, session.metrics().pipelineErrorCount());
        assertTrue(renderer.stopCount() >= 1);
        assertFalse(session.pipeline().metrics().running());
        assertEquals(0, manager.size());
        renderer.completeTermination();
        channel.finishAndReleaseAll();
    }

    @Test
    void synchronousResponseWriteFailureFailsSessionStopsComponentsAndCloses() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = manager(renderer);
        EmbeddedChannel channel = new EmbeddedChannel();
        AudioSession session = manager.open(channel);
        AudioChannelHandler handler = new AudioChannelHandler(manager, () -> 99L);
        ChannelHandlerContext context = synchronousWriteFailureContext(channel);

        assertDoesNotThrow(() -> handler.channelRead0(context, handshake(48_000, 2, 16)));
        renderer.completeStart();
        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertEquals(SessionState.FAILED, session.state());
        assertTrue(renderer.stopCount() >= 1);
        assertFalse(session.pipeline().metrics().running());
        manager.channelInactive(channel.id());
        assertEquals(0, manager.size());
        renderer.completeTermination();
        channel.finishAndReleaseAll();
    }

    @Test
    void channelLifecycleCreatesRoutesAndRemovesSession() {
        SessionManager manager = simulatedManager();
        EmbeddedChannel channel = channel(manager);
        AudioSession session = manager.find(channel.id()).orElseThrow();

        channel.writeInbound(handshake(48_000, 2, 16));
        channel.runPendingTasks();
        assertEquals(SessionState.READY, session.state());
        channel.writeInbound(audio(48_000, 2, new byte[3_840]));
        assertEquals(SessionState.STREAMING, session.state());
        channel.close();
        channel.runPendingTasks();

        assertEquals(SessionState.CLOSED, session.state());
        assertEquals(0, manager.size());
        channel.finishAndReleaseAll();
    }

    @Test
    void closesAndFailsChannelForAudioBeforeHandshake() {
        SessionManager manager = simulatedManager();
        EmbeddedChannel channel = channel(manager);
        AudioSession session = manager.find(channel.id()).orElseThrow();

        channel.writeInbound(audio(48_000, 2, new byte[4]));
        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertEquals(SessionState.FAILED, session.state());
        assertEquals(1, session.metrics().protocolErrorCount());
        assertEquals(0, manager.size());
        channel.finishAndReleaseAll();
    }

    @Test
    void heartbeatAndLegalUnsupportedControlKeepReadyConnectionOpen() {
        SessionManager manager = simulatedManager();
        EmbeddedChannel channel = channel(manager);
        AudioSession session = manager.find(channel.id()).orElseThrow();
        channel.writeInbound(handshake(48_000, 2, 16));
        channel.runPendingTasks();
        channel.readOutbound();

        channel.writeInbound(new HeartbeatPacket(2, 3));
        channel.writeInbound(new ControlPacket(
                3,
                4,
                ControlPacket.ControlCommand.PAUSE
        ));

        assertTrue(channel.isOpen());
        assertEquals(SessionState.READY, session.state());
        assertEquals(1, session.metrics().heartbeatPacketCount());
        assertEquals(1, session.metrics().ignoredControlPacketCount());
        channel.finishAndReleaseAll();
    }

    @Test
    void legalControlBeforeHandshakeClosesAsIllegalState() {
        SessionManager manager = simulatedManager();
        EmbeddedChannel channel = channel(manager);
        AudioSession session = manager.find(channel.id()).orElseThrow();

        channel.writeInbound(new ControlPacket(
                1,
                2,
                ControlPacket.ControlCommand.STOP
        ));
        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertEquals(SessionState.FAILED, session.state());
        assertEquals(1, session.metrics().protocolErrorCount());
        channel.finishAndReleaseAll();
    }

    @Test
    void decoderFailureFailsRemovesAndClosesTheSession() {
        SessionManager manager = simulatedManager();
        EmbeddedChannel channel = channel(manager);
        AudioSession session = manager.find(channel.id()).orElseThrow();

        channel.pipeline().fireExceptionCaught(new CorruptedFrameException("bad packet"));
        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertEquals(SessionState.FAILED, session.state());
        assertEquals(1, session.metrics().protocolErrorCount());
        assertEquals(0, manager.size());
        channel.finishAndReleaseAll();
    }

    @Test
    void invalidProtocolVersionClosesWithoutWritingResponseBytes() {
        SessionManager manager = simulatedManager();
        EmbeddedChannel channel = new EmbeddedChannel(
                new PacketDecoder(),
                new PacketEncoder(),
                new AudioChannelHandler(manager, () -> 99L)
        );
        ByteBuf invalidHeader = Unpooled.buffer(PacketHeader.HEADER_SIZE)
                .writeShort(PacketHeader.MAGIC)
                .writeByte(2)
                .writeByte(PacketType.HANDSHAKE.value())
                .writeLong(1)
                .writeLong(2)
                .writeInt(0);

        channel.writeInbound(invalidHeader);
        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertNull(channel.readOutbound());
        channel.finishAndReleaseAll();
    }

    @Test
    void inboundHandshakeResponseClosesWithoutSendingAnotherResponse() {
        SessionManager manager = simulatedManager();
        EmbeddedChannel channel = channel(manager, () -> 99L);

        channel.writeInbound(new HandshakeResponsePacket(
                1,
                2,
                3,
                HandshakeResponseStatus.ACCEPTED,
                48_000,
                (byte) 2,
                (byte) 16
        ));
        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertNull(channel.readOutbound());
        channel.finishAndReleaseAll();
    }

    private static void assertCanonicalFormat(HandshakeResponsePacket response) {
        assertEquals(48_000, response.serverSampleRate());
        assertEquals((byte) 2, response.serverChannels());
        assertEquals((byte) 16, response.serverBitDepth());
    }

    private static SessionManager manager(ControllableAudioRenderer renderer) {
        renderer.completeStart();
        return pendingManager(renderer);
    }

    private static SessionManager simulatedManager() {
        return new SessionManager((sessionId, pipeline, failureListener) ->
                new SimulatedAudioRenderer(
                        sessionId,
                        pipeline,
                        RendererConfig.stableDefault(),
                        new DiscardingPcmOutput(),
                        JitterSource.none(),
                        failureListener
                )
        );
    }

    private static SessionManager pendingManager(ControllableAudioRenderer renderer) {
        return new SessionManager((sessionId, pipeline, failureListener) -> {
            renderer.observe(pipeline);
            renderer.attachFailureListener(failureListener);
            return renderer;
        });
    }

    private static EmbeddedChannel channel(SessionManager manager) {
        return new EmbeddedChannel(new AudioChannelHandler(manager));
    }

    private static EmbeddedChannel channel(SessionManager manager, LongSupplier timestampMicros) {
        return new EmbeddedChannel(new AudioChannelHandler(manager, timestampMicros));
    }

    private static EmbeddedChannel channel(ControllableAudioRenderer renderer) {
        return channel(manager(renderer), () -> 99L);
    }

    private static ChannelHandlerContext synchronousWriteFailureContext(EmbeddedChannel channel) {
        return (ChannelHandlerContext) Proxy.newProxyInstance(
                AudioChannelHandlerTest.class.getClassLoader(),
                new Class<?>[] { ChannelHandlerContext.class },
                (proxy, method, arguments) -> switch(method.getName()) {
                    case "channel" -> channel;
                    case "executor" -> channel.eventLoop();
                    case "writeAndFlush" -> throw new IllegalStateException("synchronous write failed");
                    case "close" -> channel.close();
                    case "toString" -> "synchronousWriteFailureContext";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == arguments[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                }
        );
    }

    private static ChannelHandlerContext rejectedSchedulingContext(
            Channel channel,
            AtomicInteger responseWrites
    ) {
        EventExecutor rejected = (EventExecutor) Proxy.newProxyInstance(
                AudioChannelHandlerTest.class.getClassLoader(),
                new Class<?>[] { EventExecutor.class },
                (proxy, method, arguments) -> {
                    if(method.getName().equals("execute")) {
                        throw new RejectedExecutionException("event loop is shut down");
                    }
                    if(method.getName().equals("toString")) {
                        return "rejectedEventExecutor";
                    }
                    throw new UnsupportedOperationException(method.getName());
                }
        );
        return (ChannelHandlerContext) Proxy.newProxyInstance(
                AudioChannelHandlerTest.class.getClassLoader(),
                new Class<?>[] { ChannelHandlerContext.class },
                (proxy, method, arguments) -> switch(method.getName()) {
                    case "channel" -> channel;
                    case "executor" -> rejected;
                    case "writeAndFlush" -> {
                        responseWrites.incrementAndGet();
                        yield channel.newSucceededFuture();
                    }
                    case "close" -> channel.close();
                    case "toString" -> "rejectedSchedulingContext";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == arguments[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                }
        );
    }

    private static final class ControllableCloseChannel {
        private final EmbeddedChannel delegate = new EmbeddedChannel();
        private final AtomicInteger closeCount = new AtomicInteger();
        private final AtomicReference<DefaultChannelPromise> closeFutureReference =
                new AtomicReference<>();
        private final DefaultChannelPromise closeFuture;
        private final Channel channel = (Channel) Proxy.newProxyInstance(
                AudioChannelHandlerTest.class.getClassLoader(),
                new Class<?>[] { Channel.class },
                (proxy, method, arguments) -> {
                    if(method.getName().equals("close") && method.getParameterCount() == 0) {
                        closeCount.incrementAndGet();
                        return closeFutureReference.get();
                    }
                    if(method.getName().equals("eventLoop")) {
                        return delegate.eventLoop();
                    }
                    try {
                        return method.invoke(delegate, arguments);
                    } catch(InvocationTargetException invocationFailure) {
                        throw invocationFailure.getCause();
                    }
                }
        );

        private ControllableCloseChannel() {
            closeFuture = new DefaultChannelPromise(channel, delegate.eventLoop());
            closeFutureReference.set(closeFuture);
        }

        private Channel channel() {
            return channel;
        }

        private int closeCount() {
            return closeCount.get();
        }

        private void failClose(Throwable failure) {
            closeFuture.tryFailure(failure);
        }

        private void finishAndReleaseAll() {
            delegate.finishAndReleaseAll();
        }
    }

    private static HandshakePacket handshake(int sampleRate, int channels, int bitDepth) {
        return new HandshakePacket(1, 2, sampleRate, (byte) channels, (byte) bitDepth);
    }

    private static AudioPacket audio(int sampleRate, int channels, byte[] pcm) {
        return new AudioPacket(2, 3, sampleRate, (byte) channels, (short) 20, pcm);
    }

    private static final class ControllableWriteHandler
            extends ChannelOutboundHandlerAdapter {
        private Object message;
        private ChannelPromise promise;

        @Override
        public void write(
                ChannelHandlerContext ctx,
                Object message,
                ChannelPromise promise
        ) {
            this.message = message;
            this.promise = promise;
        }

        private HandshakeResponsePacket response() {
            return assertInstanceOf(HandshakeResponsePacket.class, message);
        }

        private void succeed() {
            promise.setSuccess();
        }

        private void fail(Throwable failure) {
            promise.setFailure(failure);
        }
    }
}
