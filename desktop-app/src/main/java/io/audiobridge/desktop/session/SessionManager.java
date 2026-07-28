package io.audiobridge.desktop.session;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.desktop.audio.pipeline.AudioPipeline;
import io.audiobridge.protocol.Packet;
import io.audiobridge.protocol.message.AudioPacket;
import io.audiobridge.protocol.message.ControlPacket;
import io.audiobridge.protocol.message.HandshakePacket;
import io.audiobridge.protocol.message.HeartbeatPacket;
import io.netty.channel.Channel;
import io.netty.channel.ChannelId;
import io.netty.handler.codec.CorruptedFrameException;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public final class SessionManager {
    public static final int DEFAULT_PIPELINE_CAPACITY_BYTES = 19_200;

    private final ConcurrentHashMap<ChannelId, ManagedSession> sessions =
            new ConcurrentHashMap<>();
    private final int pipelineCapacityBytes;

    public SessionManager() {
        this(DEFAULT_PIPELINE_CAPACITY_BYTES);
    }

    public SessionManager(int pipelineCapacityBytes) {
        if(pipelineCapacityBytes <= 0
                || pipelineCapacityBytes % PcmAudioFormat.DESKTOP_PCM.frameSizeBytes() != 0) {
            throw new IllegalArgumentException(
                    "Pipeline capacity must be positive and sample-frame aligned: "
                            + pipelineCapacityBytes
            );
        }
        this.pipelineCapacityBytes = pipelineCapacityBytes;
    }

    public AudioSession open(Channel channel) {
        Objects.requireNonNull(channel, "Channel must not be null");
        AudioSession session = new AudioSession(
                channel.id().asLongText(),
                new AudioPipeline(PcmAudioFormat.DESKTOP_PCM, pipelineCapacityBytes)
        );
        ManagedSession managed = new ManagedSession(channel, session);
        ManagedSession existing = sessions.putIfAbsent(channel.id(), managed);
        if(existing != null) {
            throw new IllegalStateException(
                    "Session already exists for channel " + channel.id().asLongText()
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
        ManagedSession managed = sessions.remove(channelId);
        if(managed != null) {
            managed.session().onChannelInactive();
        }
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
        List<CompletableFuture<Void>> completions = new ArrayList<>(snapshot.length);
        for(ManagedSession managed : snapshot) {
            Channel channel = managed.channel();
            CompletableFuture<Void> completion = new CompletableFuture<>();
            completions.add(completion);
            try {
                channel.eventLoop().execute(() -> closeManaged(managed, completion));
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

    private void closeManaged(
            ManagedSession managed,
            CompletableFuture<Void> completion
    ) {
        Channel channel = managed.channel();
        AudioSession session = managed.session();
        if(!sessions.remove(channel.id(), managed)) {
            completion.complete(null);
            return;
        }

        try {
            session.requestClose();
            channel.close().addListener(close -> {
                try {
                    session.onChannelInactive();
                    if(close.isSuccess()) {
                        completion.complete(null);
                    } else {
                        completion.completeExceptionally(close.cause());
                    }
                } catch(Throwable e) {
                    completion.completeExceptionally(e);
                }
            });
        } catch(Throwable e) {
            channel.close();
            completion.completeExceptionally(e);
        }
    }

    private record ManagedSession(Channel channel, AudioSession session) {
    }
}
