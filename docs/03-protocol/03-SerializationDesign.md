# AudioBridge Serialization Design

> Last audited: 2026-07-27

## Components

- `PacketEncoder extends MessageToByteEncoder<Packet>` writes one complete big-endian frame.
- `PacketDecoder extends ByteToMessageDecoder` accumulates a TCP byte stream and emits zero or more complete packets.

The current implementation performs length-field framing directly in `PacketDecoder`; it does not install a separate Netty `LengthFieldBasedFrameDecoder`.

## Encoding

Before writing the header, the encoder derives the exact payload length from the concrete implemented packet type:

1. AUDIO: `11 + pcmData.length`
2. HANDSHAKE: `6`
3. HEARTBEAT: `0`
4. CONTROL: `1`

The derived value must equal `packet.header().payloadLength()`. Unsupported packet classes are rejected instead of emitting a header-only or ambiguous frame.

## Streaming decode

The decoder:

1. waits for all 24 header bytes without changing `readerIndex`;
2. validates Magic, version, type, and `payloadLength`;
3. waits for `24 + payloadLength` bytes;
4. advances once and creates a slice limited to exactly the declared payload;
5. validates the message-specific fixed fields and consumes the entire slice;
6. emits the packet, then repeats while another complete frame is buffered.

This handles both TCP half packets and sticky packets. The payload slice prevents a corrupt inner length from reading into a following frame.

## Error handling

Malformed input raises Netty `CorruptedFrameException`. Because the protocol has no escape framing or checksum with which to find a trustworthy next boundary, the desktop channel handler closes that connection. Maximum-length checks occur before allocation.

## Test contract

Protocol tests exercise real Netty `EmbeddedChannel` pipelines for:

- Packet -> Encoder -> bytes -> Decoder -> Packet for every implemented type
- actual Audio encoded size and declared payload length
- TCP half packet and sticky packet behavior
- invalid Magic and version
- negative and oversized `payloadLength`
- fixed-length trailing bytes and Audio inner-length mismatch
- reserved unimplemented message types
