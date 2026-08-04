package io.audiobridge.protocol.codec;

import io.audiobridge.protocol.Packet;
import io.audiobridge.protocol.PacketHeader;
import io.audiobridge.protocol.PacketType;
import io.audiobridge.protocol.message.AudioPacket;
import io.audiobridge.protocol.message.ControlPacket;
import io.audiobridge.protocol.message.HandshakePacket;
import io.audiobridge.protocol.message.HandshakeResponsePacket;
import io.audiobridge.protocol.message.HandshakeResponseStatus;
import io.audiobridge.protocol.message.HeartbeatPacket;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Encodes and decodes Wire frames, validating structural framing and payload consistency only.
 * Session and audio layers validate negotiated format, sample-frame alignment, and normal packet cadence.
 */
public final class PacketCodec {

    public int encodedLength(Packet packet) {
        return PacketHeader.HEADER_SIZE + payloadLength(packet);
    }

    public void encode(Packet packet, ByteBuffer destination) {
        if (destination == null) {
            throw new ProtocolCodecException("Destination buffer must not be null");
        }

        PacketHeader header = header(packet);
        int payloadLength = payloadLength(packet);
        if (header.payloadLength() != payloadLength) {
            throw new ProtocolCodecException(
                    "Declared payload length " + header.payloadLength()
                            + " does not match encoded payload length " + payloadLength
            );
        }

        int fullLength = PacketHeader.HEADER_SIZE + payloadLength;
        if (destination.remaining() < fullLength) {
            throw new ProtocolCodecException(
                    "Destination buffer has " + destination.remaining()
                            + " bytes remaining but needs " + fullLength
            );
        }

        ByteBuffer output = destination.duplicate().order(ByteOrder.BIG_ENDIAN);
        output.putShort(header.magic());
        output.put(header.version());
        output.put(header.type().value());
        output.putLong(header.sequence());
        output.putLong(header.timestamp());
        output.putInt(payloadLength);
        encodePayload(packet, output);
        destination.position(destination.position() + fullLength);
    }

    public Packet decodeNext(ByteBuffer source) {
        if (source == null) {
            throw new ProtocolCodecException("Source buffer must not be null");
        }

        ByteBuffer input = source.duplicate().order(ByteOrder.BIG_ENDIAN);
        if (input.remaining() < PacketHeader.HEADER_SIZE) {
            return null;
        }

        short magic = input.getShort();
        if (magic != PacketHeader.MAGIC) {
            throw new ProtocolCodecException("Invalid magic: " + Integer.toHexString(magic & 0xFFFF));
        }

        byte version = input.get();
        if (version != PacketHeader.VERSION) {
            throw new ProtocolCodecException("Unsupported protocol version: " + Byte.toUnsignedInt(version));
        }

        PacketType type = packetType(input.get());
        if (type == PacketType.DISCOVERY || type == PacketType.DISCONNECT) {
            throw new ProtocolCodecException("Packet type is reserved but not implemented: " + type);
        }

        long sequence = input.getLong();
        long timestamp = input.getLong();
        int payloadLength = input.getInt();
        if (payloadLength < 0 || payloadLength > PacketHeader.MAX_PAYLOAD_LENGTH) {
            throw new ProtocolCodecException("Invalid payload length: " + payloadLength);
        }
        if (input.remaining() < payloadLength) {
            return null;
        }

        ByteBuffer payload = input.slice().order(ByteOrder.BIG_ENDIAN);
        payload.limit(payloadLength);
        Packet packet = decodePayload(type, sequence, timestamp, payload);
        if (payload.hasRemaining()) {
            throw new ProtocolCodecException(
                    "Unread payload bytes for " + type + ": " + payload.remaining()
            );
        }

        source.position(source.position() + PacketHeader.HEADER_SIZE + payloadLength);
        return packet;
    }

    private static PacketHeader header(Packet packet) {
        if (packet == null || packet.header() == null) {
            throw new ProtocolCodecException("Packet and packet header must not be null");
        }
        return packet.header();
    }

    private static int payloadLength(Packet packet) {
        if (packet instanceof AudioPacket audio) {
            if (audio.pcmData() == null) {
                throw new ProtocolCodecException("AUDIO pcm data must not be null");
            }
            return 11 + audio.pcmData().length;
        }
        if (packet instanceof HandshakePacket) {
            return 6;
        }
        if (packet instanceof HandshakeResponsePacket) {
            return 15;
        }
        if (packet instanceof ControlPacket) {
            return 1;
        }
        if (packet instanceof HeartbeatPacket) {
            return 0;
        }
        throw new ProtocolCodecException("Unsupported packet type: " + packet);
    }

    private static void encodePayload(Packet packet, ByteBuffer output) {
        if (packet instanceof AudioPacket audio) {
            output.putInt(audio.sampleRate());
            output.put(audio.channels());
            output.putShort(audio.frameDuration());
            output.putInt(audio.pcmData().length);
            output.put(audio.pcmData());
        } else if (packet instanceof HandshakePacket handshake) {
            output.putInt(handshake.sampleRate());
            output.put(handshake.channels());
            output.put(handshake.bitDepth());
        } else if (packet instanceof HandshakeResponsePacket response) {
            output.putLong(response.requestSequence());
            output.put(response.status().value());
            output.putInt(response.serverSampleRate());
            output.put(response.serverChannels());
            output.put(response.serverBitDepth());
        } else if (packet instanceof ControlPacket control) {
            output.put((byte) control.command().value());
        }
    }

    private static Packet decodePayload(PacketType type, long sequence, long timestamp, ByteBuffer payload) {
        try {
            return switch (type) {
                case AUDIO -> decodeAudio(sequence, timestamp, payload);
                case HANDSHAKE -> {
                    requireLength(type, payload, 6);
                    yield new HandshakePacket(sequence, timestamp, payload.getInt(), payload.get(), payload.get());
                }
                case HANDSHAKE_RESPONSE -> {
                    requireLength(type, payload, 15);
                    yield new HandshakeResponsePacket(
                            sequence, timestamp, payload.getLong(), HandshakeResponseStatus.from(payload.get()),
                            payload.getInt(), payload.get(), payload.get()
                    );
                }
                case CONTROL -> {
                    requireLength(type, payload, 1);
                    yield new ControlPacket(sequence, timestamp, ControlPacket.ControlCommand.from(payload.get()));
                }
                case HEARTBEAT -> {
                    requireLength(type, payload, 0);
                    yield new HeartbeatPacket(sequence, timestamp);
                }
                case DISCOVERY, DISCONNECT -> throw new ProtocolCodecException(
                        "Packet type is reserved but not implemented: " + type
                );
            };
        } catch (IllegalArgumentException exception) {
            throw new ProtocolCodecException(exception.getMessage(), exception);
        }
    }

    private static AudioPacket decodeAudio(long sequence, long timestamp, ByteBuffer payload) {
        if (payload.remaining() < 11) {
            throw new ProtocolCodecException("AUDIO payload must contain 11 bytes of metadata");
        }
        int sampleRate = payload.getInt();
        byte channels = payload.get();
        short frameDuration = payload.getShort();
        int pcmLength = payload.getInt();
        if (pcmLength < 0 || pcmLength != payload.remaining()) {
            throw new ProtocolCodecException(
                    "AUDIO pcmLength " + pcmLength
                            + " does not match remaining payload bytes " + payload.remaining()
            );
        }
        byte[] pcmData = new byte[pcmLength];
        payload.get(pcmData);
        return new AudioPacket(sequence, timestamp, sampleRate, channels, frameDuration, pcmData);
    }

    private static void requireLength(PacketType type, ByteBuffer payload, int expectedLength) {
        if (payload.remaining() != expectedLength) {
            throw new ProtocolCodecException(
                    type + " payload length must be " + expectedLength + " bytes, but was " + payload.remaining()
            );
        }
    }

    private static PacketType packetType(byte value) {
        try {
            return PacketType.from(value);
        } catch (IllegalArgumentException exception) {
            throw new ProtocolCodecException(exception.getMessage(), exception);
        }
    }
}
