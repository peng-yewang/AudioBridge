package io.audiobridge.protocol.message;

import io.audiobridge.protocol.Packet;
import io.audiobridge.protocol.PacketHeader;
import io.audiobridge.protocol.PacketType;

import java.util.Objects;

public class HandshakeResponsePacket implements Packet {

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
