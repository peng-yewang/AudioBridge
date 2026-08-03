package io.audiobridge.desktop.session;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.desktop.audio.pipeline.AudioPipeline;
import io.audiobridge.desktop.audio.renderer.AudioRenderer;
import io.audiobridge.protocol.message.AudioPacket;
import io.audiobridge.protocol.message.ControlPacket;
import io.audiobridge.protocol.message.HandshakePacket;
import io.audiobridge.protocol.message.HandshakeResponseStatus;
import io.audiobridge.protocol.message.HeartbeatPacket;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

public final class AudioSession {
    private static final long NO_PENDING_HANDSHAKE = Long.MIN_VALUE;
    private static final System.Logger LOGGER =
            System.getLogger(AudioSession.class.getName());

    private final String sessionId;
    private final AudioPipeline pipeline;
    private final AudioRenderer renderer;
    private final LongSupplier nanoTime;
    private final long connectedAtNanos;
    private final AtomicLong handshakePacketCount = new AtomicLong();
    private final AtomicLong audioPacketCount = new AtomicLong();
    private final AtomicLong audioBytes = new AtomicLong();
    private final AtomicLong heartbeatPacketCount = new AtomicLong();
    private final AtomicLong ignoredControlPacketCount = new AtomicLong();
    private final AtomicLong protocolErrorCount = new AtomicLong();
    private final AtomicLong pipelineErrorCount = new AtomicLong();

    private volatile SessionState state = SessionState.CONNECTED;
    private volatile long lastActivityNanos;
    private volatile String failureReason;
    private long pendingHandshakeSequence = NO_PENDING_HANDSHAKE;

    public AudioSession(
            String sessionId,
            AudioPipeline pipeline,
            AudioRenderer renderer
    ) {
        this(sessionId, pipeline, renderer, System::nanoTime);
    }

    AudioSession(
            String sessionId,
            AudioPipeline pipeline,
            AudioRenderer renderer,
            LongSupplier nanoTime
    ) {
        this.sessionId = Objects.requireNonNull(sessionId, "Session id must not be null");
        this.pipeline = Objects.requireNonNull(pipeline, "Audio pipeline must not be null");
        this.renderer = Objects.requireNonNull(renderer, "Audio renderer must not be null");
        this.nanoTime = Objects.requireNonNull(nanoTime, "Clock must not be null");
        connectedAtNanos = nanoTime.getAsLong();
        lastActivityNanos = connectedAtNanos;
    }

    public SessionState state() {
        return state;
    }

    public AudioPipeline pipeline() {
        return pipeline;
    }

    public synchronized HandshakeProgress onHandshake(HandshakePacket packet) {
        Objects.requireNonNull(packet, "Handshake packet must not be null");
        handshakePacketCount.incrementAndGet();
        touch();
        long requestSequence = packet.header().sequence();
        if(state != SessionState.CONNECTED) {
            failProtocol("Duplicate handshake in state " + state);
            return new HandshakeDecision(
                    requestSequence,
                    HandshakeResponseStatus.INVALID_STATE
            );
        }

        transition(SessionEvent.HANDSHAKE_RECEIVED);
        String formatFailure = handshakeFormatFailure(packet);
        if(formatFailure != null) {
            failProtocol(formatFailure);
            return new HandshakeDecision(
                    requestSequence,
                    HandshakeResponseStatus.UNSUPPORTED_AUDIO_FORMAT
            );
        }
        try {
            pipeline.start();
        } catch(RuntimeException e) {
            failPipeline("Failed to start audio pipeline", e);
            return new HandshakeDecision(requestSequence, HandshakeResponseStatus.SERVER_ERROR);
        }
        CompletableFuture<Void> readiness;
        try {
            readiness = Objects.requireNonNull(
                    renderer.start(),
                    "Audio renderer readiness must not be null"
            );
        } catch(RuntimeException e) {
            failPipeline("Failed to start audio renderer", e);
            return new HandshakeDecision(requestSequence, HandshakeResponseStatus.SERVER_ERROR);
        }
        pendingHandshakeSequence = requestSequence;
        return new PendingHandshake(requestSequence, readiness);
    }

    public synchronized Optional<HandshakeDecision> completeHandshake(
            long requestSequence,
            Throwable failure
    ) {
        if(state != SessionState.NEGOTIATING
                || pendingHandshakeSequence != requestSequence) {
            return Optional.empty();
        }
        pendingHandshakeSequence = NO_PENDING_HANDSHAKE;
        if(failure != null) {
            failPipeline("Failed to start audio renderer", unwrap(failure));
            return Optional.of(new HandshakeDecision(
                    requestSequence,
                    HandshakeResponseStatus.SERVER_ERROR
            ));
        }
        transition(SessionEvent.HANDSHAKE_ACCEPTED);
        return Optional.of(new HandshakeDecision(
                requestSequence,
                HandshakeResponseStatus.ACCEPTED
        ));
    }

    public void onAudio(AudioPacket packet) {
        Objects.requireNonNull(packet, "Audio packet must not be null");
        touch();
        if(state == SessionState.CONNECTED || state == SessionState.NEGOTIATING) {
            throw rejectProtocol("Audio received before handshake was accepted");
        }
        if(state != SessionState.READY && state != SessionState.STREAMING) {
            throw rejectProtocol("Audio is not valid in state " + state);
        }

        try {
            pipeline.accept(packet);
        } catch(IllegalArgumentException e) {
            throw rejectProtocol("Invalid audio packet: " + e.getMessage(), e);
        } catch(RuntimeException e) {
            failPipeline("Audio pipeline rejected packet unexpectedly", e);
            throw new SessionException("Audio pipeline rejected packet unexpectedly", e);
        }

        transition(SessionEvent.AUDIO_RECEIVED);
        audioPacketCount.incrementAndGet();
        audioBytes.addAndGet(packet.pcmData().length);
    }

    public void onHeartbeat(HeartbeatPacket packet) {
        Objects.requireNonNull(packet, "Heartbeat packet must not be null");
        if(!isLiveState()) {
            return;
        }
        transition(SessionEvent.HEARTBEAT_RECEIVED);
        heartbeatPacketCount.incrementAndGet();
        touch();
    }

    public void onControl(ControlPacket packet) {
        Objects.requireNonNull(packet, "Control packet must not be null");
        touch();
        if(state != SessionState.READY && state != SessionState.STREAMING) {
            throw rejectProtocol("Control " + packet.command() + " is not valid in state " + state);
        }
        transition(SessionEvent.CONTROL_IGNORED);
        ignoredControlPacketCount.incrementAndGet();
        LOGGER.log(
                System.Logger.Level.WARNING,
                "Ignoring unsupported control {0} for session {1}",
                packet.command(),
                sessionId
        );
    }

    public void requestClose() {
        if(state == SessionState.CLOSED || state == SessionState.FAILED) {
            stopComponents();
            return;
        }
        transition(SessionEvent.CLOSE_REQUESTED);
        stopComponents();
    }

    public void onChannelInactive() {
        if(state == SessionState.FAILED || state == SessionState.CLOSED) {
            stopComponents();
            return;
        }
        transition(SessionEvent.CLOSE_REQUESTED);
        transition(SessionEvent.CHANNEL_INACTIVE);
        stopComponents();
    }

    public void onProtocolError(String reason) {
        failProtocol(reason);
    }

    public void onPipelineError(String reason, Throwable cause) {
        failPipeline(reason, cause);
    }

    public SessionMetrics metrics() {
        return new SessionMetrics(
                sessionId,
                state,
                connectedAtNanos,
                lastActivityNanos,
                handshakePacketCount.get(),
                audioPacketCount.get(),
                audioBytes.get(),
                heartbeatPacketCount.get(),
                ignoredControlPacketCount.get(),
                protocolErrorCount.get(),
                pipelineErrorCount.get(),
                failureReason,
                pipeline.metrics(),
                renderer.metrics()
        );
    }

    public CompletableFuture<Void> rendererTermination() {
        return renderer.termination();
    }

    private String handshakeFormatFailure(HandshakePacket packet) {
        if(packet.sampleRate() != PcmAudioFormat.DESKTOP_PCM.sampleRate()) {
            return "Unsupported sample rate: " + packet.sampleRate();
        }
        int channels = Byte.toUnsignedInt(packet.channels());
        if(channels != PcmAudioFormat.DESKTOP_PCM.channels()) {
            return "Unsupported channel count: " + channels;
        }
        int bitDepth = Byte.toUnsignedInt(packet.bitDepth());
        if(bitDepth != PcmAudioFormat.DESKTOP_PCM.bitDepth()) {
            return "Unsupported bit depth: " + bitDepth;
        }
        return null;
    }

    private SessionException rejectProtocol(String reason) {
        failProtocol(reason);
        return new SessionException(reason);
    }

    private SessionException rejectProtocol(String reason, Throwable cause) {
        failProtocol(reason);
        return new SessionException(reason, cause);
    }

    private void failProtocol(String reason) {
        Objects.requireNonNull(reason, "Protocol failure reason must not be null");
        if(state == SessionState.FAILED || state == SessionState.CLOSED) {
            stopComponents();
            return;
        }
        failureReason = reason;
        protocolErrorCount.incrementAndGet();
        transition(SessionEvent.PROTOCOL_ERROR);
        stopComponents();
    }

    private void failPipeline(String reason, Throwable cause) {
        Objects.requireNonNull(reason, "Pipeline failure reason must not be null");
        if(state == SessionState.FAILED || state == SessionState.CLOSED) {
            stopComponents();
            return;
        }
        failureReason = reason;
        pipelineErrorCount.incrementAndGet();
        transition(SessionEvent.PIPELINE_ERROR);
        stopComponents();
    }

    private void stopComponents() {
        try {
            renderer.stop();
        } finally {
            pipeline.stop();
        }
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable unwrapped = failure;
        while((unwrapped instanceof CompletionException || unwrapped instanceof ExecutionException)
                && unwrapped.getCause() != null) {
            unwrapped = unwrapped.getCause();
        }
        return unwrapped;
    }

    private void touch() {
        lastActivityNanos = nanoTime.getAsLong();
    }

    private boolean isLiveState() {
        return state == SessionState.CONNECTED
                || state == SessionState.NEGOTIATING
                || state == SessionState.READY
                || state == SessionState.STREAMING;
    }

    private synchronized void transition(SessionEvent event) {
        SessionState next = switch(event) {
            case HANDSHAKE_RECEIVED -> requireState(event, SessionState.CONNECTED, SessionState.NEGOTIATING);
            case HANDSHAKE_ACCEPTED -> requireState(event, SessionState.NEGOTIATING, SessionState.READY);
            case AUDIO_RECEIVED -> switch(state) {
                case READY -> SessionState.STREAMING;
                case STREAMING -> SessionState.STREAMING;
                default -> illegalTransition(event);
            };
            case HEARTBEAT_RECEIVED -> isLiveState() ? state : illegalTransition(event);
            case CONTROL_IGNORED -> switch(state) {
                case READY, STREAMING -> state;
                default -> illegalTransition(event);
            };
            case CLOSE_REQUESTED -> switch(state) {
                case CONNECTED, NEGOTIATING, READY, STREAMING -> SessionState.CLOSING;
                case CLOSING, CLOSED, FAILED -> state;
            };
            case CHANNEL_INACTIVE -> switch(state) {
                case CLOSING -> SessionState.CLOSED;
                case CLOSED, FAILED -> state;
                default -> illegalTransition(event);
            };
            case PROTOCOL_ERROR, PIPELINE_ERROR -> switch(state) {
                case CLOSED, FAILED -> state;
                default -> SessionState.FAILED;
            };
        };
        state = next;
    }

    private SessionState requireState(
            SessionEvent event,
            SessionState required,
            SessionState next
    ) {
        if(state != required) {
            return illegalTransition(event);
        }
        return next;
    }

    private SessionState illegalTransition(SessionEvent event) {
        throw new IllegalStateException("Illegal session transition: " + state + " + " + event);
    }
}
