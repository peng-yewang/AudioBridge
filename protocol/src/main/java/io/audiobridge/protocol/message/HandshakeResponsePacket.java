package io.audiobridge.protocol.message;

import io.audiobridge.protocol.Packet;
import io.audiobridge.protocol.PacketHeader;
import io.audiobridge.protocol.PacketType;

import java.util.Objects;

public class HandshakeResponsePacket implements Packet {

    private static final int CANONICAL_SAMPLE_RATE = 48_000;
    private static final byte CANONICAL_CHANNELS = 2;
    private static final byte CANONICAL_BIT_DEPTH = 16;

    private final PacketHeader header;
    private final long requestSequence;
    private final HandshakeResponseStatus status;
    private final int serverSampleRate;
    private final byte serverChannels;
    private final byte serverBitDepth;

    public HandshakeResponsePacket(
            long sequence,
            long timestamp,
            long requestSequence,
            HandshakeResponseStatus status,
            int serverSampleRate,
            byte serverChannels,
            byte serverBitDepth
    ) {
        if(serverSampleRate != CANONICAL_SAMPLE_RATE
                || serverChannels != CANONICAL_CHANNELS
                || serverBitDepth != CANONICAL_BIT_DEPTH) {
            throw new IllegalArgumentException(
                    "Handshake response audio format must be 48000 Hz, 2 channels, 16-bit"
            );
        }

        this.requestSequence = requestSequence;
        this.status = Objects.requireNonNull(status);
        this.serverSampleRate = serverSampleRate;
        this.serverChannels = serverChannels;
        this.serverBitDepth = serverBitDepth;
        this.header = new PacketHeader(
                PacketType.HANDSHAKE_RESPONSE,
                sequence,
                timestamp,
                15
        );
    }

    @Override
    public PacketHeader header() {
        return header;
    }

    public long requestSequence() {
        return requestSequence;
    }

    public HandshakeResponseStatus status() {
        return status;
    }

    public int serverSampleRate() {
        return serverSampleRate;
    }

    public byte serverChannels() {
        return serverChannels;
    }

    public byte serverBitDepth() {
        return serverBitDepth;
    }
}
