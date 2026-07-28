package io.audiobridge.desktop.session;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.desktop.audio.pipeline.AudioPipeline;
import io.audiobridge.desktop.audio.renderer.AudioRenderer;
import io.audiobridge.desktop.audio.renderer.AudioRendererFactory;
import io.audiobridge.desktop.audio.renderer.DiscardingPcmOutput;
import io.audiobridge.desktop.audio.renderer.JitterSource;
import io.audiobridge.desktop.audio.renderer.RendererConfig;
import io.audiobridge.desktop.audio.renderer.SimulatedAudioRenderer;
import io.audiobridge.protocol.Packet;
import io.audiobridge.protocol.message.AudioPacket;
import io.audiobridge.protocol.message.ControlPacket;
import io.audiobridge.protocol.message.HandshakePacket;
import io.audiobridge.protocol.message.HeartbeatPacket;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelId;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.util.concurrent.GenericFutureListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class SessionManager {
    public static final int DEFAULT_PIPELINE_CAPACITY_BYTES = 19_200;

    private final ConcurrentHashMap<ChannelId, ManagedSession> sessions =
            new ConcurrentHashMap<>();
    private final Set<CompletableFuture<Void>> terminatingSessions =
            ConcurrentHashMap.newKeySet();
    private final int pipelineCapacityBytes;
    private final AudioRendererFactory rendererFactory;

    public SessionManager() {
        this(DEFAULT_PIPELINE_CAPACITY_BYTES, SessionManager::createDefaultRenderer);
    }

    public SessionManager(int pipelineCapacityBytes) {
        this(pipelineCapacityBytes, SessionManager::createDefaultRenderer);
    }

    public SessionManager(AudioRendererFactory rendererFactory) {
        this(DEFAULT_PIPELINE_CAPACITY_BYTES, rendererFactory);
    }

    public SessionManager(
            int pipelineCapacityBytes,
            AudioRendererFactory rendererFactory
    ) {
        if(pipelineCapacityBytes <= 0
                || pipelineCapacityBytes % PcmAudioFormat.DESKTOP_PCM.frameSizeBytes() != 0) {
            throw new IllegalArgumentException(
                    "Pipeline capacity must be positive and sample-frame aligned: "
                            + pipelineCapacityBytes
            );
        }
        this.pipelineCapacityBytes = pipelineCapacityBytes;
        this.rendererFactory = Objects.requireNonNull(
                rendererFactory,
                "Audio renderer factory must not be null"
        );
    }

    public AudioSession open(Channel channel) {
        Objects.requireNonNull(channel, "Channel must not be null");
        String sessionId = channel.id().asLongText();
        AudioPipeline pipeline = new AudioPipeline(
                PcmAudioFormat.DESKTOP_PCM,
                pipelineCapacityBytes
        );
        AtomicReference<AudioSession> sessionReference = new AtomicReference<>();
        AudioRenderer renderer = Objects.requireNonNull(
                rendererFactory.create(
                        sessionId,
                        pipeline,
                        failure -> postRendererFailure(
                                channel,
                                sessionReference,
                                failure
                        )
                ),
                "Audio renderer factory returned null"
        );
        AudioSession session = new AudioSession(sessionId, pipeline, renderer);
        sessionReference.set(session);
        ManagedSession managed = new ManagedSession(channel, session);
        ManagedSession existing = sessions.putIfAbsent(channel.id(), managed);
        if(existing != null) {
            session.requestClose();
            throw new IllegalStateException(
                    "Session already exists for channel " + sessionId
            );
        }
        return session;
    }

    public void route(ChannelId channelId, Packet packet) {
        Objects.requireNonNull(channelId, "Channel id must not be null");
        Objects.requireNonNull(packet, "Packet must not be null");
        AudioSession session = requireSession(channelId).session();

        if(packet instanceof HandshakePacket handshake) {
            session.onHandshake(handshake);
        } else if(packet instanceof AudioPacket audio) {
            session.onAudio(audio);
        } else if(packet instanceof HeartbeatPacket heartbeat) {
            session.onHeartbeat(heartbeat);
        } else if(packet instanceof ControlPacket control) {
            session.onControl(control);
        } else {
            String reason = "Unsupported packet class: " + packet.getClass().getName();
            session.onProtocolError(reason);
            throw new SessionException(reason);
        }
    }

    public void channelInactive(ChannelId channelId) {
        if(channelId == null) {
            return;
        }
        ManagedSession managed = sessions.get(channelId);
        if(managed == null) {
            return;
        }
        trackShutdown(managed);
        if(!sessions.remove(channelId, managed) || !managed.beginShutdown()) {
            return;
        }

        Throwable inactiveFailure = null;
        try {
            managed.session().onChannelInactive();
        } catch(Throwable failure) {
            inactiveFailure = failure;
        }
        completeAfterRenderer(
                managed.session(),
                inactiveFailure,
                managed.shutdownCompletion()
        );
    }

    public void fail(ChannelId channelId, Throwable cause) {
        if(channelId == null) {
            return;
        }
        ManagedSession managed = sessions.get(channelId);
        if(managed == null) {
            return;
        }
        Throwable failure = cause == null
                ? new IllegalStateException("Unknown channel pipeline failure")
                : cause;
        String reason = failure.getMessage() == null
                ? failure.getClass().getSimpleName()
                : failure.getMessage();
        if(failure instanceof CorruptedFrameException || failure instanceof SessionException) {
            managed.session().onProtocolError(reason);
        } else {
            managed.session().onPipelineError(reason, failure);
        }
    }

    public Optional<AudioSession> find(ChannelId channelId) {
        if(channelId == null) {
            return Optional.empty();
        }
        ManagedSession managed = sessions.get(channelId);
        return managed == null ? Optional.empty() : Optional.of(managed.session());
    }

    public CompletableFuture<Void> closeAll() {
        ManagedSession[] snapshot = sessions.values().toArray(ManagedSession[]::new);
        List<CompletableFuture<Void>> completions = new ArrayList<>(
                terminatingSessions.size() + snapshot.length
        );
        completions.addAll(terminatingSessions);
        for(ManagedSession managed : snapshot) {
            Channel channel = managed.channel();
            CompletableFuture<Void> completion = trackShutdown(managed);
            completions.add(completion);
            try {
                channel.eventLoop().execute(() -> closeManaged(managed));
            } catch(RuntimeException e) {
                completion.completeExceptionally(e);
            }
        }
        return CompletableFuture.allOf(completions.toArray(CompletableFuture[]::new));
    }

    public int size() {
        return sessions.size();
    }

    private ManagedSession requireSession(ChannelId channelId) {
        ManagedSession managed = sessions.get(channelId);
        if(managed == null) {
            throw new SessionException(
                    "No active session for channel " + channelId.asLongText()
            );
        }
        return managed;
    }

    private void closeManaged(ManagedSession managed) {
        Channel channel = managed.channel();
        AudioSession session = managed.session();
        trackShutdown(managed);
        if(!sessions.remove(channel.id(), managed) || !managed.beginShutdown()) {
            return;
        }

        Throwable requestFailure = null;
        try {
            session.requestClose();
        } catch(Throwable e) {
            requestFailure = e;
        }

        ChannelFuture closeFuture;
        try {
            closeFuture = channel.close();
        } catch(Throwable closeInvocationFailure) {
            completeAfterRenderer(
                    session,
                    appendFailure(requestFailure, closeInvocationFailure),
                    managed.shutdownCompletion()
            );
            return;
        }
        observeCloseAndRenderer(
                session,
                closeFuture,
                requestFailure,
                managed.shutdownCompletion()
        );
    }

    private void postRendererFailure(
            Channel channel,
            AtomicReference<AudioSession> sessionReference,
            Throwable failure
    ) {
        channel.eventLoop().execute(() -> {
            AudioSession session = sessionReference.get();
            if(session != null) {
                handleRendererFailure(channel, session, failure);
            }
        });
    }

    private void handleRendererFailure(
            Channel channel,
            AudioSession session,
            Throwable cause
    ) {
        ManagedSession managed = sessions.get(channel.id());
        if(managed == null || managed.session() != session) {
            return;
        }
        Throwable failure = cause == null
                ? new IllegalStateException("Unknown audio renderer failure")
                : cause;
        String detail = failure.getMessage() == null
                ? failure.getClass().getSimpleName()
                : failure.getMessage();
        session.onPipelineError("Audio renderer failed: " + detail, failure);
        channel.close();
    }

    private CompletableFuture<Void> trackShutdown(ManagedSession managed) {
        CompletableFuture<Void> completion = managed.shutdownCompletion();
        if(terminatingSessions.add(completion)) {
            completion.whenComplete(
                    (ignored, failure) -> terminatingSessions.remove(completion)
            );
        }
        return completion;
    }

    private static void completeAfterRenderer(
            AudioSession session,
            Throwable initialFailure,
            CompletableFuture<Void> completion
    ) {
        session.rendererTermination().whenComplete((ignored, rendererFailure) -> {
            complete(completion, appendFailure(initialFailure, rendererFailure));
        });
    }

    private static void observeCloseAndRenderer(
            AudioSession session,
            ChannelFuture closeFuture,
            Throwable requestFailure,
            CompletableFuture<Void> completion
    ) {
        CompletableFuture<Throwable> channelOutcome = new CompletableFuture<>();
        CompletableFuture<Throwable> rendererOutcome = new CompletableFuture<>();
        AtomicReference<Throwable> closeFailures = new AtomicReference<>(requestFailure);
        AtomicBoolean closeHandled = new AtomicBoolean();

        GenericFutureListener<ChannelFuture> closeListener = close -> {
            if(!closeHandled.compareAndSet(false, true)) {
                return;
            }
            Throwable failure = appendFailure(
                    closeFailures.get(),
                    close.isSuccess() ? null : close.cause()
            );
            try {
                session.onChannelInactive();
            } catch(Throwable inactiveFailure) {
                failure = appendFailure(failure, inactiveFailure);
            }
            channelOutcome.complete(failure);
        };
        try {
            closeFuture.addListener(closeListener);
        } catch(Throwable listenerFailure) {
            closeFailures.updateAndGet(
                    failure -> appendFailure(failure, listenerFailure)
            );
            closeFuture.addListener(closeListener);
        }
        session.rendererTermination().whenComplete(
                (ignored, rendererFailure) -> rendererOutcome.complete(rendererFailure)
        );
        channelOutcome.thenCombine(rendererOutcome, SessionManager::appendFailure)
                .whenComplete((failure, combinationFailure) -> complete(
                        completion,
                        appendFailure(failure, combinationFailure)
                ));
    }

    private static Throwable appendFailure(Throwable primary, Throwable additional) {
        if(primary == null) {
            return additional;
        }
        if(additional != null && additional != primary) {
            primary.addSuppressed(additional);
        }
        return primary;
    }

    private static void complete(
            CompletableFuture<Void> completion,
            Throwable failure
    ) {
        if(failure == null) {
            completion.complete(null);
        } else {
            completion.completeExceptionally(failure);
        }
    }

    private static AudioRenderer createDefaultRenderer(
            String sessionId,
            AudioPipeline pipeline,
            java.util.function.Consumer<Throwable> failureListener
    ) {
        return new SimulatedAudioRenderer(
                sessionId,
                pipeline,
                RendererConfig.stableDefault(),
                new DiscardingPcmOutput(),
                JitterSource.none(),
                failureListener
        );
    }

    private static final class ManagedSession {
        private final Channel channel;
        private final AudioSession session;
        private final AtomicBoolean shutdownStarted = new AtomicBoolean();
        private final CompletableFuture<Void> shutdownCompletion = new CompletableFuture<>();

        private ManagedSession(Channel channel, AudioSession session) {
            this.channel = channel;
            this.session = session;
        }

        private Channel channel() {
            return channel;
        }

        private AudioSession session() {
            return session;
        }

        private boolean beginShutdown() {
            return shutdownStarted.compareAndSet(false, true);
        }

        private CompletableFuture<Void> shutdownCompletion() {
            return shutdownCompletion;
        }
    }
}
