package io.audiobridge.protocol.message;

public enum HandshakeResponseStatus {
    ACCEPTED((byte) 0x00),
    UNSUPPORTED_AUDIO_FORMAT((byte) 0x01),
    INVALID_STATE((byte) 0x02),
    SERVER_ERROR((byte) 0x03);

    private final byte value;

    HandshakeResponseStatus(byte value) {
        this.value = value;
    }

    public byte value() {
        return value;
    }

    public static HandshakeResponseStatus from(byte value) {
        for(HandshakeResponseStatus status : values()) {
            if(status.value == value) {
                return status;
            }
        }
        throw new IllegalArgumentException(
                "Unknown handshake response status: " + Byte.toUnsignedInt(value)
        );
    }
}
