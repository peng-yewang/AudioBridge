package io.audiobridge.desktop.session;

import io.audiobridge.desktop.audio.renderer.AudioRendererFactory;
import io.audiobridge.desktop.audio.renderer.ControllableAudioRenderer;
import io.audiobridge.desktop.handler.AudioChannelHandler;
import io.audiobridge.protocol.message.AudioPacket;
import io.audiobridge.protocol.message.ControlPacket;
import io.audiobridge.protocol.message.HandshakePacket;
import io.audiobridge.protocol.message.HeartbeatPacket;
import io.netty.channel.DefaultChannelId;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionManagerTest {

    @Test
    void managesAndRoutesASessionByChannelId() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        EmbeddedChannel channel = new EmbeddedChannel();

        AudioSession session = manager.open(channel);
        assertSame(session, manager.find(channel.id()).orElseThrow());
        manager.route(channel.id(), handshake());
        manager.route(channel.id(), new HeartbeatPacket(2, 3));
        manager.route(channel.id(), audio());
        manager.route(channel.id(), new ControlPacket(
                4,
                5,
                ControlPacket.ControlCommand.START
        ));

        assertEquals(SessionState.STREAMING, session.state());
        assertEquals(1, session.metrics().heartbeatPacketCount());
        assertEquals(1, session.metrics().ignoredControlPacketCount());
        manager.channelInactive(channel.id());
        assertEquals(SessionState.CLOSED, session.state());
        assertEquals(0, manager.size());
        renderer.completeTermination();
        channel.finishAndReleaseAll();
    }

    @Test
    void closeAllDoesNotCompleteUntilChannelAndRendererHaveTerminated() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        EmbeddedChannel channel = new EmbeddedChannel();
        AudioSession session = manager.open(channel);
        manager.route(channel.id(), handshake());

        CompletableFuture<Void> close = manager.closeAll();
        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertEquals(SessionState.CLOSED, session.state());
        assertFalse(close.isDone());

        renderer.completeTermination();
        close.join();

        assertTrue(close.isDone());
        channel.finishAndReleaseAll();
    }

    @Test
    void multipleSessionsTerminateIndependentlyBeforeCloseAllCompletes() {
        ControllableAudioRenderer firstRenderer = new ControllableAudioRenderer();
        ControllableAudioRenderer secondRenderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(firstRenderer, secondRenderer));
        EmbeddedChannel first = new EmbeddedChannel(DefaultChannelId.newInstance());
        EmbeddedChannel second = new EmbeddedChannel(DefaultChannelId.newInstance());
        AudioSession firstSession = manager.open(first);
        AudioSession secondSession = manager.open(second);
        manager.route(first.id(), handshake());
        manager.route(second.id(), handshake());

        CompletableFuture<Void> firstClose = manager.closeAll();
        first.runPendingTasks();
        second.runPendingTasks();

        assertFalse(firstClose.isDone());
        firstRenderer.completeTermination();
        assertFalse(firstClose.isDone());
        secondRenderer.completeTermination();
        firstClose.join();
        manager.closeAll().join();

        assertEquals(0, manager.size());
        assertFalse(first.isOpen());
        assertFalse(second.isOpen());
        assertEquals(SessionState.CLOSED, firstSession.state());
        assertEquals(SessionState.CLOSED, secondSession.state());
        first.finishAndReleaseAll();
        second.finishAndReleaseAll();
    }

    @Test
    void closeAllRunsAfterAlreadyQueuedSessionEventsAndEndsAsANormalClose() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        EmbeddedChannel channel = new EmbeddedChannel();
        AudioSession session = manager.open(channel);
        manager.route(channel.id(), handshake());

        channel.eventLoop().execute(() -> manager.route(channel.id(), audio()));
        CompletableFuture<Void> close = manager.closeAll();
        channel.runPendingTasks();
        assertFalse(close.isDone());
        renderer.completeTermination();
        close.join();

        assertEquals(SessionState.CLOSED, session.state());
        assertEquals(1, session.metrics().audioPacketCount());
        assertEquals(0, session.metrics().protocolErrorCount());
        assertEquals(0, session.metrics().pipelineErrorCount());
        assertEquals(0, manager.size());
        channel.finishAndReleaseAll();
    }

    @Test
    void naturalChannelInactivityKeepsRendererTerminationVisibleToCloseAll() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        EmbeddedChannel channel = new EmbeddedChannel();
        AudioSession session = manager.open(channel);
        manager.route(channel.id(), handshake());

        manager.channelInactive(channel.id());
        CompletableFuture<Void> close = manager.closeAll();

        assertEquals(SessionState.CLOSED, session.state());
        assertEquals(0, manager.size());
        assertEquals(1, renderer.stopCount());
        assertFalse(close.isDone());

        renderer.completeTermination();
        close.join();
        channel.finishAndReleaseAll();
    }

    @Test
    void rendererBackgroundFailureIsPostedToEventLoopBeforeFailingAndClosingChannel() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        EmbeddedChannel channel = new EmbeddedChannel(new AudioChannelHandler(manager));
        AudioSession session = manager.find(channel.id()).orElseThrow();
        channel.writeInbound(handshake());

        renderer.reportFailure(new IllegalStateException("render loop failed"));

        assertTrue(channel.isOpen());
        assertEquals(SessionState.READY, session.state());

        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertEquals(SessionState.FAILED, session.state());
        assertEquals(1, session.metrics().pipelineErrorCount());
        assertEquals(0, manager.size());
        renderer.completeTermination();
        manager.closeAll().join();
        channel.finishAndReleaseAll();
    }

    @Test
    void lateFailureFromRemovedSessionCannotFailReplacementOnSameChannelId() {
        ControllableAudioRenderer removedRenderer = new ControllableAudioRenderer();
        ControllableAudioRenderer replacementRenderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(removedRenderer, replacementRenderer));
        EmbeddedChannel channel = new EmbeddedChannel();
        AudioSession removed = manager.open(channel);
        manager.route(channel.id(), handshake());
        manager.channelInactive(channel.id());

        AudioSession replacement = manager.open(channel);
        manager.route(channel.id(), handshake());
        removedRenderer.reportFailure(new IllegalStateException("late renderer failure"));
        channel.runPendingTasks();

        assertEquals(SessionState.CLOSED, removed.state());
        assertEquals(SessionState.READY, replacement.state());
        assertTrue(channel.isOpen());

        CompletableFuture<Void> close = manager.closeAll();
        channel.runPendingTasks();
        removedRenderer.completeTermination();
        replacementRenderer.completeTermination();
        close.join();
        channel.finishAndReleaseAll();
    }

    @Test
    void rendererFactoryFailureDoesNotPublishPartialSession() {
        SessionManager manager = new SessionManager((sessionId, pipeline, listener) -> {
            throw new IllegalStateException("factory failed");
        });
        EmbeddedChannel channel = new EmbeddedChannel();

        assertThrows(IllegalStateException.class, () -> manager.open(channel));
        assertEquals(0, manager.size());

        channel.finishAndReleaseAll();
    }

    @Test
    void missingChannelIdCannotReceivePackets() {
        SessionManager manager = new SessionManager();
        EmbeddedChannel channel = new EmbeddedChannel();

        SessionException error = org.junit.jupiter.api.Assertions.assertThrows(
                SessionException.class,
                () -> manager.route(channel.id(), handshake())
        );

        assertTrue(error.getMessage().contains("No active session"));
        channel.finishAndReleaseAll();
    }

    private static HandshakePacket handshake() {
        return new HandshakePacket(1, 2, 48000, (byte) 2, (byte) 16);
    }

    private static AudioPacket audio() {
        return new AudioPacket(3, 4, 48000, (byte) 2, (short) 20, new byte[4]);
    }

    private static AudioRendererFactory factory(ControllableAudioRenderer... renderers) {
        Queue<ControllableAudioRenderer> remaining =
                new ConcurrentLinkedQueue<>(Arrays.asList(renderers));
        return (sessionId, pipeline, failureListener) -> {
            ControllableAudioRenderer renderer = remaining.remove();
            renderer.observe(pipeline);
            renderer.attachFailureListener(failureListener);
            return renderer;
        };
    }
}
