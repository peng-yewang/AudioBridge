package io.audiobridge.desktop.handler;

import io.audiobridge.desktop.audio.renderer.ControllableAudioRenderer;
import io.audiobridge.desktop.session.AudioSession;
import io.audiobridge.desktop.session.SessionManager;
import io.audiobridge.desktop.session.SessionState;
import io.audiobridge.protocol.message.AudioPacket;
import io.audiobridge.protocol.message.ControlPacket;
import io.audiobridge.protocol.message.HandshakePacket;
import io.audiobridge.protocol.message.HeartbeatPacket;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AudioChannelHandlerTest {

    @Test
    void rendererStartFailureFailsSessionAndClosesChannel() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer()
                .failStartWith(new IllegalStateException("renderer start failed"));
        SessionManager manager = new SessionManager((sessionId, pipeline, failureListener) -> {
            renderer.observe(pipeline);
            renderer.attachFailureListener(failureListener);
            return renderer;
        });
        EmbeddedChannel channel = channel(manager);
        AudioSession session = manager.find(channel.id()).orElseThrow();

        channel.writeInbound(handshake(48000, 2, 16));
        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertEquals(SessionState.FAILED, session.state());
        assertEquals(1, session.metrics().pipelineErrorCount());
        assertTrue(renderer.stopCount() >= 1);
        assertEquals(0, manager.size());
        renderer.completeTermination();
        manager.closeAll().join();
        channel.finishAndReleaseAll();
    }

    @Test
    void channelLifecycleCreatesRoutesAndRemovesSession() {
        SessionManager manager = new SessionManager();
        EmbeddedChannel channel = channel(manager);
        AudioSession session = manager.find(channel.id()).orElseThrow();

        channel.writeInbound(handshake(48000, 2, 16));
        assertEquals(SessionState.READY, session.state());
        channel.writeInbound(audio(48000, 2, new byte[4]));
        assertEquals(SessionState.STREAMING, session.state());
        channel.close();
        channel.runPendingTasks();

        assertEquals(SessionState.CLOSED, session.state());
        assertEquals(0, manager.size());
        channel.finishAndReleaseAll();
    }

    @Test
    void closesAndFailsChannelForAudioBeforeHandshake() {
        SessionManager manager = new SessionManager();
        EmbeddedChannel channel = channel(manager);
        AudioSession session = manager.find(channel.id()).orElseThrow();

        channel.writeInbound(audio(48000, 2, new byte[4]));
        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertEquals(SessionState.FAILED, session.state());
        assertEquals(1, session.metrics().protocolErrorCount());
        assertEquals(0, manager.size());
        channel.finishAndReleaseAll();
    }

    @Test
    void closesAndFailsChannelForIncompatibleOrDuplicateHandshake() {
        SessionManager incompatibleManager = new SessionManager();
        EmbeddedChannel incompatible = channel(incompatibleManager);
        AudioSession incompatibleSession = incompatibleManager.find(incompatible.id()).orElseThrow();
        incompatible.writeInbound(handshake(44100, 2, 16));
        incompatible.runPendingTasks();

        SessionManager duplicateManager = new SessionManager();
        EmbeddedChannel duplicate = channel(duplicateManager);
        AudioSession duplicateSession = duplicateManager.find(duplicate.id()).orElseThrow();
        duplicate.writeInbound(handshake(48000, 2, 16));
        duplicate.writeInbound(handshake(48000, 2, 16));
        duplicate.runPendingTasks();

        assertFalse(incompatible.isOpen());
        assertEquals(SessionState.FAILED, incompatibleSession.state());
        assertFalse(duplicate.isOpen());
        assertEquals(SessionState.FAILED, duplicateSession.state());
        incompatible.finishAndReleaseAll();
        duplicate.finishAndReleaseAll();
    }

    @Test
    void heartbeatAndLegalUnsupportedControlKeepReadyConnectionOpen() {
        SessionManager manager = new SessionManager();
        EmbeddedChannel channel = channel(manager);
        AudioSession session = manager.find(channel.id()).orElseThrow();
        channel.writeInbound(handshake(48000, 2, 16));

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
        SessionManager manager = new SessionManager();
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
        SessionManager manager = new SessionManager();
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

    private static EmbeddedChannel channel(SessionManager manager) {
        return new EmbeddedChannel(new AudioChannelHandler(manager));
    }

    private static HandshakePacket handshake(int sampleRate, int channels, int bitDepth) {
        return new HandshakePacket(1, 2, sampleRate, (byte) channels, (byte) bitDepth);
    }

    private static AudioPacket audio(int sampleRate, int channels, byte[] pcm) {
        return new AudioPacket(2, 3, sampleRate, (byte) channels, (short) 20, pcm);
    }
}
