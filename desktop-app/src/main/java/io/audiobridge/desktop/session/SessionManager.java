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
import io.audiobridge.protocol.message.HandshakeResponsePacket;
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
import java.util.concurrent.atomic.AtomicInteger;

public final class SessionManager {
    public static final int DEFAULT_PIPELINE_CAPACITY_BYTES = 19_200;

    private final ConcurrentHashMap<ChannelId, ManagedSession> sessions =
            new ConcurrentHashMap<>();
    private final Set<CompletableFuture<Void>> terminatingSessions =
            ConcurrentHashMap.newKeySet();
    private final Object lifecycleMonitor = new Object();
    private final int pipelineCapacityBytes;
    private final AudioRendererFactory rendererFactory;
    private boolean acceptingSessions = true;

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
        OpenResult result = null;
        synchronized(lifecycleMonitor) {
            if(acceptingSessions) {
                result = openAdmitted(channel);
            }
        }

        if(result != null) {
            if(result.existing() != null) {
                result.session().requestClose();
                throw new IllegalStateException(
                        "Session already exists for channel "
                                + channel.id().asLongText()
                );
            }
            if(!result.pendingFailures().isEmpty()) {
                for(PreparedRendererFailure pending : result.pendingFailures()) {
                    handleRendererFailure(
                            result.managed(),
                            pending.attempt(),
                            normalizeRendererFailure(pending.failure())
                    );
                }
                Throwable failure = normalizeRendererFailure(
                        result.pendingFailures().get(0).failure()
                );
                throw new SessionException(
                        "Audio renderer failed during session creation",
                        failure
                );
            }
            return result.session();
        }

        IllegalStateException rejection = new IllegalStateException(
                "Session manager is shutting down"
        );
        try {
            channel.close();
        } catch(Throwable closeFailure) {
            rejection.addSuppressed(closeFailure);
        }
        throw rejection;
    }

    private OpenResult openAdmitted(Channel channel) {
        String sessionId = channel.id().asLongText();
        AudioPipeline pipeline = new AudioPipeline(
                PcmAudioFormat.DESKTOP_PCM,
                pipelineCapacityBytes
        );
        SessionPublication publication = new SessionPublication();
        AudioRenderer renderer = Objects.requireNonNull(
                rendererFactory.create(
                        sessionId,
                        pipeline,
                        failure -> postRendererFailure(publication, failure)
                ),
                "Audio renderer factory returned null"
        );
        AudioSession session = new AudioSession(sessionId, pipeline, renderer);
        ManagedSession managed = new ManagedSession(channel, session);
        ManagedSession existing = sessions.putIfAbsent(channel.id(), managed);
        if(existing != null) {
            publication.cancel();
            return new OpenResult(session, managed, existing, List.of());
        }
        List<Throwable> pendingFailures = publication.publish(managed);
        List<PreparedRendererFailure> preparedFailures = new ArrayList<>(
                pendingFailures.size()
        );
        for(Throwable pending : pendingFailures) {
            ShutdownAttempt attempt = beginShutdownAttempt(managed);
            Throwable rendererFailure = normalizeRendererFailure(pending);
            attempt.record(rendererFailure, FailurePriority.RENDERER);
            preparedFailures.add(new PreparedRendererFailure(
                    rendererFailure,
                    attempt
            ));
        }
        return new OpenResult(session, managed, existing, List.copyOf(preparedFailures));
    }

    public SessionRouteResult route(ChannelId channelId, Packet packet) {
        Objects.requireNonNull(channelId, "Channel id must not be null");
        Objects.requireNonNull(packet, "Packet must not be null");
        AudioSession session = requireSession(channelId).session();

        if(packet instanceof HandshakePacket handshake) {
            return SessionRouteResult.handshake(session.onHandshake(handshake));
        } else if(packet instanceof AudioPacket audio) {
            session.onAudio(audio);
            return SessionRouteResult.noResponse();
        } else if(packet instanceof HeartbeatPacket heartbeat) {
            session.onHeartbeat(heartbeat);
            return SessionRouteResult.noResponse();
        } else if(packet instanceof ControlPacket control) {
            session.onControl(control);
            return SessionRouteResult.noResponse();
        } else if(packet instanceof HandshakeResponsePacket) {
            String reason = "HANDSHAKE_RESPONSE direction is not valid from client to Desktop";
            session.onProtocolError(reason);
            throw new SessionException(reason);
        } else {
            String reason = "Unsupported packet class: " + packet.getClass().getName();
            session.onProtocolError(reason);
            throw new SessionException(reason);
        }
    }

    public Optional<HandshakeDecision> completeHandshake(
            ChannelId channelId,
            long requestSequence,
            Throwable failure
    ) {
        if(channelId == null) {
            return Optional.empty();
        }
        ManagedSession managed = sessions.get(channelId);
        return managed == null
                ? Optional.empty()
                : managed.session().completeHandshake(requestSequence, failure);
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

        try {
            managed.session().onChannelInactive();
        } catch(Throwable failure) {
            managed.recordFailure(failure, FailurePriority.COMPONENT_STOP);
        }
        completeAfterRenderer(managed);
    }

    public void fail(ChannelId channelId, Throwable cause) {
        if(channelId == null) {
            return;
        }
        ManagedSession managed = sessions.get(channelId);
        if(managed == null) {
            return;
        }
        failSession(managed.session(), normalizeChannelFailure(cause));
    }

    public boolean abort(ChannelId channelId, Throwable cause) {
        if(channelId == null) {
            return false;
        }
        ManagedSession managed = sessions.get(channelId);
        if(managed == null) {
            return false;
        }
        Throwable failure = normalizeChannelFailure(cause);
        trackShutdown(managed);
        if(!sessions.remove(channelId, managed) || !managed.beginShutdown()) {
            return false;
        }
        managed.recordFailure(failure, FailurePriority.ABORT);
        try {
            failSession(managed.session(), failure);
        } catch(Throwable stateFailure) {
            managed.recordFailure(stateFailure, FailurePriority.COMPONENT_STOP);
        }
        closeClaimedSession(managed);
        return true;
    }

    private static void failSession(AudioSession session, Throwable failure) {
        String reason = failure.getMessage() == null
                ? failure.getClass().getSimpleName()
                : failure.getMessage();
        if(failure instanceof CorruptedFrameException || failure instanceof SessionException) {
            session.onProtocolError(reason);
        } else {
            session.onPipelineError(reason, failure);
        }
    }

    private static Throwable normalizeChannelFailure(Throwable cause) {
        return cause == null
                ? new IllegalStateException("Unknown channel pipeline failure")
                : cause;
    }

    public Optional<AudioSession> find(ChannelId channelId) {
        if(channelId == null) {
            return Optional.empty();
        }
        ManagedSession managed = sessions.get(channelId);
        return managed == null ? Optional.empty() : Optional.of(managed.session());
    }

    public CompletableFuture<Void> closeAll() {
        ManagedSession[] snapshot;
        List<CompletableFuture<Void>> completions;
        synchronized(lifecycleMonitor) {
            acceptingSessions = false;
            snapshot = sessions.values().toArray(ManagedSession[]::new);
            completions = new ArrayList<>(terminatingSessions);
            for(ManagedSession managed : snapshot) {
                completions.add(trackShutdown(managed));
            }
        }
        for(ManagedSession managed : snapshot) {
            Channel channel = managed.channel();
            ShutdownAttempt attempt = managed.beginAttempt();
            try {
                channel.eventLoop().execute(() -> closeManaged(managed, attempt));
            } catch(RuntimeException e) {
                attempt.record(e, FailurePriority.SCHEDULING);
                closeManaged(managed, attempt);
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

    private void closeManaged(ManagedSession managed, ShutdownAttempt attempt) {
        Channel channel = managed.channel();
        AudioSession session = managed.session();
        trackShutdown(managed);
        try {
            if(!sessions.remove(channel.id(), managed) || !managed.beginShutdown()) {
                return;
            }

            try {
                session.requestClose();
            } catch(Throwable e) {
                managed.recordFailure(e, FailurePriority.COMPONENT_STOP);
            }

            closeClaimedSession(managed);
        } finally {
            attempt.finish();
        }
    }

    private void postRendererFailure(
            SessionPublication publication,
            Throwable failure
    ) {
        Throwable rendererFailure = normalizeRendererFailure(failure);
        ManagedSession managed = publication.defer(rendererFailure);
        if(managed == null) {
            return;
        }
        dispatchRendererFailure(managed, rendererFailure);
    }

    private void dispatchRendererFailure(
            ManagedSession managed,
            Throwable failure
    ) {
        Throwable rendererFailure = normalizeRendererFailure(failure);
        ShutdownAttempt attempt = beginShutdownAttempt(managed);
        attempt.record(rendererFailure, FailurePriority.RENDERER);
        try {
            managed.channel().eventLoop().execute(
                    () -> handleRendererFailure(
                            managed,
                            attempt,
                            rendererFailure
                    )
            );
        } catch(RuntimeException schedulingFailure) {
            attempt.record(schedulingFailure, FailurePriority.SCHEDULING);
            handleRendererFailure(managed, attempt, rendererFailure);
        }
    }

    private void handleRendererFailure(
            ManagedSession managed,
            ShutdownAttempt attempt,
            Throwable failure
    ) {
        if(!attempt.active()) {
            return;
        }

        AudioSession session = managed.session();
        String detail = failure.getMessage() == null
                ? failure.getClass().getSimpleName()
                : failure.getMessage();
        try {
            session.onPipelineError("Audio renderer failed: " + detail, failure);
        } catch(Throwable stateFailure) {
            attempt.record(stateFailure, FailurePriority.COMPONENT_STOP);
        }

        try {
            Channel channel = managed.channel();
            if(sessions.remove(channel.id(), managed) && managed.beginShutdown()) {
                closeClaimedSession(managed);
            }
        } finally {
            attempt.finish();
        }
    }

    private static Throwable normalizeRendererFailure(Throwable cause) {
        return cause == null
                ? new IllegalStateException("Unknown audio renderer failure")
                : cause;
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

    private ShutdownAttempt beginShutdownAttempt(ManagedSession managed) {
        trackShutdown(managed);
        return managed.beginAttempt();
    }

    private static void closeClaimedSession(ManagedSession managed) {
        ChannelFuture closeFuture;
        try {
            closeFuture = managed.channel().close();
        } catch(Throwable closeInvocationFailure) {
            managed.recordFailure(
                    closeInvocationFailure,
                    FailurePriority.CHANNEL_CLOSE
            );
            completeAfterRenderer(managed);
            return;
        }
        observeCloseAndRenderer(managed, closeFuture);
    }

    private static void completeAfterRenderer(ManagedSession managed) {
        managed.session().rendererTermination().whenComplete((ignored, rendererFailure) -> {
            managed.recordFailure(
                    rendererFailure,
                    FailurePriority.RENDERER_TERMINATION
            );
            managed.finishBoundaries();
        });
    }

    private static void observeCloseAndRenderer(
            ManagedSession managed,
            ChannelFuture closeFuture
    ) {
        AtomicBoolean closeHandled = new AtomicBoolean();
        AtomicInteger remainingBoundaries = new AtomicInteger(2);

        GenericFutureListener<ChannelFuture> closeListener = close -> {
            if(!closeHandled.compareAndSet(false, true)) {
                return;
            }
            managed.recordFailure(
                    close.isSuccess() ? null : close.cause(),
                    FailurePriority.CHANNEL_CLOSE
            );
            try {
                managed.session().onChannelInactive();
            } catch(Throwable inactiveFailure) {
                managed.recordFailure(
                        inactiveFailure,
                        FailurePriority.COMPONENT_STOP
                );
            }
            finishBoundary(managed, remainingBoundaries);
        };
        try {
            closeFuture.addListener(closeListener);
        } catch(Throwable listenerFailure) {
            managed.recordFailure(
                    listenerFailure,
                    FailurePriority.CHANNEL_CLOSE
            );
            try {
                closeFuture.addListener(closeListener);
            } catch(Throwable repeatedListenerFailure) {
                managed.recordFailure(
                        repeatedListenerFailure,
                        FailurePriority.CHANNEL_CLOSE
                );
                closeHandled.set(true);
                finishBoundary(managed, remainingBoundaries);
            }
        }
        managed.session().rendererTermination().whenComplete((ignored, rendererFailure) -> {
            managed.recordFailure(
                    rendererFailure,
                    FailurePriority.RENDERER_TERMINATION
            );
            finishBoundary(managed, remainingBoundaries);
        });
    }

    private static void finishBoundary(
            ManagedSession managed,
            AtomicInteger remainingBoundaries
    ) {
        if(remainingBoundaries.decrementAndGet() == 0) {
            managed.finishBoundaries();
        }
    }

    private static Throwable appendFailure(Throwable primary, Throwable additional) {
        if(primary == null) {
            return additional;
        }
        if(additional != null && additional != primary) {
            if(additional.getCause() == primary) {
                return primary;
            }
            for(Throwable suppressed : additional.getSuppressed()) {
                if(suppressed == primary) {
                    return primary;
                }
            }
            for(Throwable suppressed : primary.getSuppressed()) {
                if(suppressed == additional) {
                    return primary;
                }
            }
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

    private enum FailurePriority {
        ABORT(0),
        RENDERER(1),
        SCHEDULING(2),
        COMPONENT_STOP(3),
        CHANNEL_CLOSE(4),
        RENDERER_TERMINATION(5);

        private final int rank;

        FailurePriority(int rank) {
            this.rank = rank;
        }
    }

    private record FailureRecord(
            Throwable failure,
            FailurePriority priority,
            long sequence
    ) {}

    private record CompletionDecision(boolean complete, Throwable failure) {
        private static final CompletionDecision NONE =
                new CompletionDecision(false, null);
    }

    private record PreparedRendererFailure(
            Throwable failure,
            ShutdownAttempt attempt
    ) {}

    private record OpenResult(
            AudioSession session,
            ManagedSession managed,
            ManagedSession existing,
            List<PreparedRendererFailure> pendingFailures
    ) {}

    private static final class SessionPublication {
        private final List<Throwable> pendingFailures = new ArrayList<>();
        private ManagedSession managed;
        private boolean canceled;

        private synchronized List<Throwable> publish(
                ManagedSession published
        ) {
            managed = published;
            List<Throwable> pending = List.copyOf(pendingFailures);
            pendingFailures.clear();
            return pending;
        }

        private synchronized void cancel() {
            canceled = true;
            pendingFailures.clear();
        }

        private synchronized ManagedSession defer(Throwable failure) {
            if(managed != null) {
                return managed;
            }
            if(canceled) {
                return null;
            }
            pendingFailures.add(failure);
            return null;
        }
    }

    private static final class ShutdownAttempt {
        private final ManagedSession managed;
        private final boolean active;
        private final AtomicBoolean finished = new AtomicBoolean();

        private ShutdownAttempt(ManagedSession managed, boolean active) {
            this.managed = managed;
            this.active = active;
        }

        private boolean active() {
            return active;
        }

        private void record(Throwable failure, FailurePriority priority) {
            if(!active || failure == null) {
                return;
            }
            managed.recordFailure(failure, priority);
        }

        private void finish() {
            if(active && finished.compareAndSet(false, true)) {
                managed.finishAttempt();
            }
        }
    }

    private static final class ManagedSession {
        private final Channel channel;
        private final AudioSession session;
        private final CompletableFuture<Void> shutdownCompletion = new CompletableFuture<>();
        private final List<FailureRecord> failures = new ArrayList<>();
        private boolean shutdownStarted;
        private boolean boundariesFinished;
        private boolean completionSealed;
        private int participants;
        private long failureSequence;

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

        private synchronized boolean beginShutdown() {
            if(shutdownStarted) {
                return false;
            }
            shutdownStarted = true;
            return true;
        }

        private CompletableFuture<Void> shutdownCompletion() {
            return shutdownCompletion;
        }

        private synchronized ShutdownAttempt beginAttempt() {
            if(completionSealed) {
                return new ShutdownAttempt(this, false);
            }
            participants++;
            return new ShutdownAttempt(this, true);
        }

        private void recordFailure(Throwable failure, FailurePriority priority) {
            if(failure == null) {
                return;
            }
            synchronized(this) {
                if(completionSealed) {
                    return;
                }
                for(int index = 0; index < failures.size(); index++) {
                    FailureRecord recorded = failures.get(index);
                    if(recorded.failure() == failure) {
                        if(priority.rank < recorded.priority().rank) {
                            failures.set(index, new FailureRecord(
                                    failure,
                                    priority,
                                    recorded.sequence()
                            ));
                        }
                        return;
                    }
                }
                failures.add(new FailureRecord(
                        failure,
                        priority,
                        failureSequence++
                ));
            }
        }

        private void finishAttempt() {
            CompletionDecision decision;
            synchronized(this) {
                participants--;
                decision = prepareCompletion();
            }
            applyCompletion(decision);
        }

        private void finishBoundaries() {
            CompletionDecision decision;
            synchronized(this) {
                boundariesFinished = true;
                decision = prepareCompletion();
            }
            applyCompletion(decision);
        }

        private CompletionDecision prepareCompletion() {
            if(completionSealed
                    || !shutdownStarted
                    || !boundariesFinished
                    || participants != 0) {
                return CompletionDecision.NONE;
            }
            completionSealed = true;
            List<FailureRecord> ordered = new ArrayList<>(failures);
            ordered.sort((first, second) -> {
                int priority = Integer.compare(
                        first.priority().rank,
                        second.priority().rank
                );
                return priority != 0
                        ? priority
                        : Long.compare(first.sequence(), second.sequence());
            });
            Throwable aggregate = null;
            for(FailureRecord record : ordered) {
                aggregate = appendFailure(aggregate, record.failure());
            }
            return new CompletionDecision(true, aggregate);
        }

        private void applyCompletion(CompletionDecision decision) {
            if(decision.complete()) {
                complete(shutdownCompletion, decision.failure());
            }
        }
    }
}
