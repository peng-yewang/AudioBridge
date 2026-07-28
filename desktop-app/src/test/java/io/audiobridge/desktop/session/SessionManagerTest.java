package io.audiobridge.desktop.session;

import io.audiobridge.protocol.message.AudioPacket;
import io.audiobridge.protocol.message.ControlPacket;
import io.audiobridge.protocol.message.HandshakePacket;
import io.audiobridge.protocol.message.HeartbeatPacket;
import io.netty.channel.DefaultChannelId;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionManagerTest {

    @Test
    void managesAndRoutesASessionByChannelId() {
        SessionManager manager = new SessionManager();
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
        channel.finishAndReleaseAll();
    }

    @Test
    void closeAllClosesChannelsAndSessionsIdempotently() {
        SessionManager manager = new SessionManager();
        EmbeddedChannel first = new EmbeddedChannel(DefaultChannelId.newInstance());
        EmbeddedChannel second = new EmbeddedChannel(DefaultChannelId.newInstance());
        AudioSession firstSession = manager.open(first);
        AudioSession secondSession = manager.open(second);
        manager.route(first.id(), handshake());
        manager.route(second.id(), handshake());

        CompletableFuture<Void> firstClose = manager.closeAll();
        first.runPendingTasks();
        second.runPendingTasks();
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
        SessionManager manager = new SessionManager();
        EmbeddedChannel channel = new EmbeddedChannel();
        AudioSession session = manager.open(channel);
        manager.route(channel.id(), handshake());

        channel.eventLoop().execute(() -> manager.route(channel.id(), audio()));
        CompletableFuture<Void> close = manager.closeAll();
        channel.runPendingTasks();
        close.join();

        assertEquals(SessionState.CLOSED, session.state());
        assertEquals(1, session.metrics().audioPacketCount());
        assertEquals(0, session.metrics().protocolErrorCount());
        assertEquals(0, session.metrics().pipelineErrorCount());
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
}
