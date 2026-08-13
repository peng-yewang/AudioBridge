package io.audiobridge.desktop.session;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.desktop.audio.pipeline.AudioPipeline;
import io.audiobridge.desktop.audio.renderer.ControllableAudioRenderer;
import io.audiobridge.protocol.message.AudioPacket;
import io.audiobridge.protocol.message.ControlPacket;
import io.audiobridge.protocol.message.HandshakePacket;
import io.audiobridge.protocol.message.HandshakeResponseStatus;
import io.audiobridge.protocol.message.HeartbeatPacket;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AudioSessionTest {

    @Test
    void acceptedHandshakeWaitsForRendererReadiness() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        AudioSession session = session(renderer);

        HandshakeProgress progress = session.onHandshake(handshake(48000, 2, 16));

        PendingHandshake pending = assertInstanceOf(PendingHandshake.class, progress);
        assertEquals(SessionState.NEGOTIATING, session.state());
        renderer.completeStart();

        HandshakeDecision decision = session.completeHandshake(
                pending.requestSequence(),
                null
        ).orElseThrow();
        assertAll(
                () -> assertEquals(HandshakeResponseStatus.ACCEPTED, decision.status()),
                () -> assertEquals(SessionState.READY, session.state())
        );
    }

    @Test
    void rendererReadinessFailureReturnsServerErrorAndStopsComponents() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        AudioSession session = session(renderer);
        HandshakeProgress progress = session.onHandshake(handshake(48000, 2, 16));
        PendingHandshake pending = assertInstanceOf(PendingHandshake.class, progress);
        IllegalStateException failure = new IllegalStateException("renderer start failed");

        renderer.failStart(failure);
        HandshakeDecision decision = session.completeHandshake(
                pending.requestSequence(),
                failure
        ).orElseThrow();

        assertAll(
                () -> assertEquals(HandshakeResponseStatus.SERVER_ERROR, decision.status()),
                () -> assertTrue(decision.closeAfterWrite()),
                () -> assertEquals(SessionState.FAILED, session.state()),
                () -> assertFalse(session.pipeline().metrics().running()),
                () -> assertEquals(1, renderer.stopCount())
        );
    }

    @Test
    void duplicateHandshakeWhileRendererIsPendingFailsTheSession() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        AudioSession session = session(renderer);

        assertInstanceOf(
                PendingHandshake.class,
                session.onHandshake(handshake(48000, 2, 16))
        );
        HandshakeDecision duplicate = assertInstanceOf(
                HandshakeDecision.class,
                session.onHandshake(handshake(48000, 2, 16))
        );

        assertAll(
                () -> assertEquals(HandshakeResponseStatus.INVALID_STATE, duplicate.status()),
                () -> assertEquals(SessionState.FAILED, session.state()),
                () -> assertEquals(1, renderer.startCount())
        );
    }

    @Test
    void audioWhileRendererIsPendingIsAProtocolFailure() {
        AudioSession session = session(new ControllableAudioRenderer());
        session.onHandshake(handshake(48000, 2, 16));

        assertThrows(
                SessionException.class,
                () -> session.onAudio(audio(1, 1, 48000, 2, new byte[4]))
        );

        assertEquals(SessionState.FAILED, session.state());
    }

    @Test
    void staleHandshakeCompletionDoesNotChangeThePendingSession() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        AudioSession session = session(renderer);
        PendingHandshake pending = assertInstanceOf(
                PendingHandshake.class,
                session.onHandshake(handshake(48000, 2, 16))
        );

        assertTrue(session.completeHandshake(pending.requestSequence() + 1, null).isEmpty());
        assertEquals(SessionState.NEGOTIATING, session.state());
        renderer.completeStart();
        assertEquals(
                HandshakeResponseStatus.ACCEPTED,
                session.completeHandshake(pending.requestSequence(), null)
                        .orElseThrow()
                        .status()
        );
    }

    @Test
    void channelInactiveBeforeRendererReadinessIgnoresTheCompletion() {
        AudioSession session = session(new ControllableAudioRenderer());
        PendingHandshake pending = assertInstanceOf(
                PendingHandshake.class,
                session.onHandshake(handshake(48000, 2, 16))
        );

        session.onChannelInactive();

        assertTrue(session.completeHandshake(pending.requestSequence(), null).isEmpty());
        assertEquals(SessionState.CLOSED, session.state());
    }

    @Test
    void concurrentCloseAndPipelineFailureCannotOverwriteFailedState() throws Exception {
        ExecutorService callers = Executors.newFixedThreadPool(2);
        try {
            for(int iteration = 0; iteration < 5_000; iteration++) {
                AudioSession session = session(new ControllableAudioRenderer());
                CountDownLatch ready = new CountDownLatch(2);
                CountDownLatch start = new CountDownLatch(1);
                Future<?> closing = callers.submit(() -> {
                    ready.countDown();
                    await(start);
                    session.requestClose();
                });
                Future<?> failing = callers.submit(() -> {
                    ready.countDown();
                    await(start);
                    session.onPipelineError(
                            "concurrent renderer failure",
                            new IllegalStateException("renderer failed")
                    );
                });
                assertTrue(ready.await(2, TimeUnit.SECONDS));
                start.countDown();
                closing.get(2, TimeUnit.SECONDS);
                failing.get(2, TimeUnit.SECONDS);

                assertEquals(
                        SessionState.FAILED,
                        session.state(),
                        "FAILED was overwritten during iteration " + iteration
                );
            }
        } finally {
            callers.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch(InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while awaiting concurrent start", interrupted);
        }
    }

    @Test
    void handshakeStartsPipelineAndRendererExactlyOnce() {
        AudioPipeline pipeline = pipeline();
        ControllableAudioRenderer renderer = new ControllableAudioRenderer().observe(pipeline);
        AudioSession session = new AudioSession(
                "test-session",
                pipeline,
                renderer,
                new MutableTicker(1)
        );

        PendingHandshake pending = assertInstanceOf(
                PendingHandshake.class,
                session.onHandshake(handshake(48000, 2, 16))
        );
        renderer.completeStart();
        HandshakeDecision decision = session.completeHandshake(
                pending.requestSequence(),
                null
        ).orElseThrow();

        assertAll(
                () -> assertEquals(HandshakeResponseStatus.ACCEPTED, decision.status()),
                () -> assertEquals(1L, decision.requestSequence()),
                () -> assertFalse(decision.closeAfterWrite()),
                () -> assertEquals(SessionState.READY, session.state()),
                () -> assertTrue(pipeline.metrics().running()),
                () -> assertTrue(renderer.pipelineRunningAtStart()),
                () -> assertEquals(1, renderer.startCount()),
                () -> assertEquals(renderer.metrics(), session.metrics().renderer()),
                () -> assertSame(renderer.termination(), session.rendererTermination())
        );
    }

    @Test
    void rendererStartFailureFailsSessionAndSignalsBothComponentsToStop() {
        AudioPipeline pipeline = pipeline();
        IllegalStateException startFailure = new IllegalStateException("renderer start failed");
        ControllableAudioRenderer renderer = new ControllableAudioRenderer()
                .observe(pipeline)
                .failStartWith(startFailure);
        AudioSession session = new AudioSession(
                "test-session",
                pipeline,
                renderer,
                new MutableTicker(1)
        );

        PendingHandshake pending = assertInstanceOf(
                PendingHandshake.class,
                session.onHandshake(handshake(48000, 2, 16))
        );
        HandshakeDecision decision = session.completeHandshake(
                pending.requestSequence(),
                startFailure
        ).orElseThrow();

        assertAll(
                () -> assertEquals(HandshakeResponseStatus.SERVER_ERROR, decision.status()),
                () -> assertTrue(decision.closeAfterWrite()),
                () -> assertEquals(SessionState.FAILED, session.state()),
                () -> assertEquals(1, session.metrics().pipelineErrorCount()),
                () -> assertFalse(pipeline.metrics().running()),
                () -> assertEquals(1, renderer.startCount()),
                () -> assertEquals(1, renderer.stopCount()),
                () -> assertFalse(session.rendererTermination().isDone())
        );
    }

    @Test
    void protocolFailureSignalsRendererStopWithoutWaitingForTermination() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        AudioSession session = session(renderer);

        session.onProtocolError("bad frame");

        assertAll(
                () -> assertEquals(SessionState.FAILED, session.state()),
                () -> assertEquals(1, renderer.stopCount()),
                () -> assertFalse(renderer.termination().isDone())
        );
    }

    @Test
    void validHandshakeAndFirstAudioReachStreaming() {
        MutableTicker ticker = new MutableTicker(100);
        AudioSession session = session(ticker);
        assertEquals(SessionState.CONNECTED, session.state());

        ticker.set(200);
        acceptHandshake(session);
        assertEquals(SessionState.READY, session.state());
        assertTrue(session.pipeline().metrics().running());

        ticker.set(300);
        session.onAudio(audio(7, 700, 48000, 2, new byte[3_840]));

        SessionMetrics metrics = session.metrics();
        assertAll(
                () -> assertEquals(SessionState.STREAMING, metrics.state()),
                () -> assertEquals(100, metrics.connectedAtNanos()),
                () -> assertEquals(300, metrics.lastActivityNanos()),
                () -> assertEquals(1, metrics.handshakePacketCount()),
                () -> assertEquals(1, metrics.audioPacketCount()),
                () -> assertEquals(3_840, metrics.audioBytes()),
                () -> assertEquals(1, metrics.pipeline().acceptedPacketCount())
        );
    }

    @Test
    void incompatibleHandshakeFormatsFailWithSpecificReasons() {
        assertHandshakeRejected(handshake(44100, 2, 16), "sample rate");
        assertHandshakeRejected(handshake(48000, 1, 16), "channel");
        assertHandshakeRejected(handshake(48000, 2, 24), "bit depth");
    }

    @Test
    void audioBeforeHandshakeIsAProtocolFailure() {
        AudioSession session = session(new MutableTicker(1));

        SessionException error = assertThrows(
                SessionException.class,
                () -> session.onAudio(audio(1, 1, 48000, 2, new byte[4]))
        );

        assertTrue(error.getMessage().contains("before handshake"));
        assertAll(
                () -> assertEquals(SessionState.FAILED, session.state()),
                () -> assertEquals(1, session.metrics().protocolErrorCount()),
                () -> assertFalse(session.pipeline().metrics().running()),
                () -> assertNotNull(session.metrics().failureReason())
        );
    }

    @Test
    void duplicateHandshakeFailsAnOtherwiseReadySession() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        AudioSession session = session(renderer);
        PendingHandshake initial = assertInstanceOf(
                PendingHandshake.class,
                session.onHandshake(handshake(48000, 2, 16))
        );
        renderer.completeStart();
        session.completeHandshake(initial.requestSequence(), null).orElseThrow();

        HandshakeDecision decision = assertInstanceOf(
                HandshakeDecision.class,
                session.onHandshake(handshake(48000, 2, 16))
        );

        assertAll(
                () -> assertEquals(HandshakeResponseStatus.INVALID_STATE, decision.status()),
                () -> assertTrue(decision.closeAfterWrite()),
                () -> assertEquals(SessionState.FAILED, session.state()),
                () -> assertFalse(session.pipeline().metrics().running()),
                () -> assertEquals(1, renderer.startCount())
        );
    }

    @Test
    void invalidAudioFormatFailsAsProtocolErrorWithoutStreaming() {
        AudioSession session = readySession();

        assertThrows(
                SessionException.class,
                () -> session.onAudio(audio(1, 1, 44100, 2, new byte[4]))
        );

        assertAll(
                () -> assertEquals(SessionState.FAILED, session.state()),
                () -> assertEquals(1, session.metrics().protocolErrorCount()),
                () -> assertEquals(0, session.metrics().pipelineErrorCount()),
                () -> assertEquals(0, session.metrics().audioPacketCount())
        );
    }

    @Test
    void nonTwentyMillisecondAudioFailsAsProtocolErrorWithoutStreaming() {
        AudioSession session = readySession();

        SessionException failure = assertThrows(
                SessionException.class,
                () -> session.onAudio(audio(
                        1,
                        1,
                        48_000,
                        2,
                        10,
                        new byte[3_840]
                ))
        );

        assertAll(
                () -> assertTrue(failure.getMessage().contains("20 ms")),
                () -> assertEquals(SessionState.FAILED, session.state()),
                () -> assertEquals(1, session.metrics().protocolErrorCount()),
                () -> assertEquals(0, session.metrics().audioPacketCount())
        );
    }

    @Test
    void nonCanonicalPcmLengthFailsAsProtocolErrorWithoutStreaming() {
        AudioSession session = readySession();

        SessionException failure = assertThrows(
                SessionException.class,
                () -> session.onAudio(audio(
                        1,
                        1,
                        48_000,
                        2,
                        20,
                        new byte[8]
                ))
        );

        assertAll(
                () -> assertTrue(failure.getMessage().contains("3840")),
                () -> assertEquals(SessionState.FAILED, session.state()),
                () -> assertEquals(1, session.metrics().protocolErrorCount()),
                () -> assertEquals(0, session.metrics().audioPacketCount())
        );
    }

    @Test
    void heartbeatUpdatesActivityWithoutChangingReadyState() {
        MutableTicker ticker = new MutableTicker(10);
        AudioSession session = session(ticker);
        ticker.set(20);
        acceptHandshake(session);

        ticker.set(30);
        session.onHeartbeat(new HeartbeatPacket(2, 3));

        assertAll(
                () -> assertEquals(SessionState.READY, session.state()),
                () -> assertEquals(30, session.metrics().lastActivityNanos()),
                () -> assertEquals(1, session.metrics().heartbeatPacketCount())
        );
    }

    @Test
    void legalUnsupportedControlIsCountedAndIgnoredAfterHandshake() {
        AudioSession session = readySession();

        session.onControl(new ControlPacket(
                1,
                2,
                ControlPacket.ControlCommand.START
        ));

        assertAll(
                () -> assertEquals(SessionState.READY, session.state()),
                () -> assertEquals(1, session.metrics().ignoredControlPacketCount()),
                () -> assertTrue(session.pipeline().metrics().running())
        );
    }

    @Test
    void controlBeforeHandshakeIsAnIllegalStateProtocolFailure() {
        AudioSession session = session(new MutableTicker(1));

        assertThrows(
                SessionException.class,
                () -> session.onControl(new ControlPacket(
                        1,
                        2,
                        ControlPacket.ControlCommand.STOP
                ))
        );

        assertEquals(SessionState.FAILED, session.state());
        assertEquals(1, session.metrics().protocolErrorCount());
    }

    @Test
    void closeRequestAndChannelInactiveAreIdempotentAndEndClosed() {
        AudioSession session = readySession();

        session.requestClose();
        session.requestClose();
        assertEquals(SessionState.CLOSING, session.state());
        session.onChannelInactive();
        session.onChannelInactive();

        assertEquals(SessionState.CLOSED, session.state());
        assertFalse(session.pipeline().metrics().running());
    }

    @Test
    void directChannelInactiveNormallyEndsClosed() {
        AudioSession session = readySession();

        session.onChannelInactive();

        assertEquals(SessionState.CLOSED, session.state());
        assertFalse(session.pipeline().metrics().running());
    }

    @Test
    void protocolAndPipelineFailuresAreTerminalAndCleanupIsRepeatable() {
        AudioSession protocolFailure = readySession();
        protocolFailure.onProtocolError("bad frame");
        protocolFailure.onProtocolError("later error");
        protocolFailure.onChannelInactive();

        AudioSession pipelineFailure = readySession();
        pipelineFailure.onPipelineError("buffer failure", new IllegalStateException("boom"));
        pipelineFailure.onPipelineError("later failure", new IllegalStateException("later"));
        pipelineFailure.onChannelInactive();

        assertAll(
                () -> assertEquals(SessionState.FAILED, protocolFailure.state()),
                () -> assertEquals(1, protocolFailure.metrics().protocolErrorCount()),
                () -> assertEquals("bad frame", protocolFailure.metrics().failureReason()),
                () -> assertFalse(protocolFailure.pipeline().metrics().running()),
                () -> assertEquals(SessionState.FAILED, pipelineFailure.state()),
                () -> assertEquals(1, pipelineFailure.metrics().pipelineErrorCount()),
                () -> assertEquals("buffer failure", pipelineFailure.metrics().failureReason()),
                () -> assertFalse(pipelineFailure.pipeline().metrics().running())
        );
    }

    private static void assertHandshakeRejected(HandshakePacket packet, String reasonFragment) {
        AudioSession session = session(new MutableTicker(1));

        HandshakeDecision decision = assertInstanceOf(
                HandshakeDecision.class,
                session.onHandshake(packet)
        );

        assertAll(
                () -> assertEquals(HandshakeResponseStatus.UNSUPPORTED_AUDIO_FORMAT, decision.status()),
                () -> assertTrue(decision.closeAfterWrite()),
                () -> assertEquals(SessionState.FAILED, session.state()),
                () -> assertEquals(1, session.metrics().protocolErrorCount()),
                () -> assertTrue(
                        session.metrics().failureReason().toLowerCase().contains(reasonFragment)
                )
        );
    }

    private static AudioSession readySession() {
        AudioSession session = session(new MutableTicker(1));
        acceptHandshake(session);
        return session;
    }

    private static void acceptHandshake(AudioSession session) {
        PendingHandshake pending = assertInstanceOf(
                PendingHandshake.class,
                session.onHandshake(handshake(48000, 2, 16))
        );
        session.completeHandshake(pending.requestSequence(), null).orElseThrow();
    }

    private static AudioSession session(LongSupplier ticker) {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        renderer.completeStart();
        return session(renderer, ticker);
    }

    private static AudioSession session(ControllableAudioRenderer renderer) {
        return session(renderer, new MutableTicker(1));
    }

    private static AudioSession session(
            ControllableAudioRenderer renderer,
            LongSupplier ticker
    ) {
        AudioPipeline pipeline = pipeline();
        renderer.observe(pipeline);
        return new AudioSession(
                "test-session",
                pipeline,
                renderer,
                ticker
        );
    }

    private static AudioPipeline pipeline() {
        return new AudioPipeline(PcmAudioFormat.DESKTOP_PCM, 16);
    }

    private static HandshakePacket handshake(int sampleRate, int channels, int bitDepth) {
        return new HandshakePacket(1, 2, sampleRate, (byte) channels, (byte) bitDepth);
    }

    private static AudioPacket audio(
            long sequence,
            long timestamp,
            int sampleRate,
            int channels,
            byte[] pcm
    ) {
        return audio(sequence, timestamp, sampleRate, channels, 20, pcm);
    }

    private static AudioPacket audio(
            long sequence,
            long timestamp,
            int sampleRate,
            int channels,
            int frameDurationMs,
            byte[] pcm
    ) {
        return new AudioPacket(
                sequence,
                timestamp,
                sampleRate,
                (byte) channels,
                (short) frameDurationMs,
                pcm
        );
    }

    private static final class MutableTicker implements LongSupplier {
        private final AtomicLong value;

        private MutableTicker(long initialValue) {
            value = new AtomicLong(initialValue);
        }

        private void set(long newValue) {
            value.set(newValue);
        }

        @Override
        public long getAsLong() {
            return value.get();
        }
    }
}
