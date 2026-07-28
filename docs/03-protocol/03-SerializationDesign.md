# AudioBridge Serialization Design

> Last audited: 2026-07-28

## Components

- `PacketEncoder extends MessageToByteEncoder<Packet>` writes one big-endian frame.
- `PacketDecoder extends ByteToMessageDecoder` accumulates a TCP stream and emits complete packets.

The implementation frames directly in `PacketDecoder`; it does not install a separate `LengthFieldBasedFrameDecoder`.

## Encoding

The encoder derives payload length from one of five implemented packet models:

| Packet | Derived payload length |
|---|---:|
| AUDIO | `11 + pcmData.length` |
| HANDSHAKE | `6` |
| HANDSHAKE_RESPONSE | `15` |
| HEARTBEAT | `0` |
| CONTROL | `1` |

The derived value must equal `packet.header().payloadLength()`. Unsupported classes are rejected rather than emitting an ambiguous frame. `HANDSHAKE_RESPONSE` serializes its fixed 15-byte payload: request sequence, status, then canonical `48000/2/16` format.

## Streaming decode and errors

The decoder waits for 24 header bytes, validates Magic/version/type/length, waits for the declared complete frame, parses a slice limited to that payload, requires the slice be fully consumed, and repeats for further buffered frames. This handles TCP half/sticky packets and prevents an inner length from entering a following frame.

Malformed input raises `CorruptedFrameException` and the handler closes the connection. Invalid/malformed frames and unsupported wire versions receive no response: `HANDSHAKE_RESPONSE` is created only after a decoded version-1 `HANDSHAKE` reaches the Desktop session decision. Maximum-length checks occur before allocation.

## Test contract

Protocol tests use Netty `EmbeddedChannel` pipelines for all five packet models, Audio size/length, half and sticky frames, invalid Magic/version, invalid lengths, trailing/fixed-field errors, Audio mismatch, reserved types, and canonical handshake-response vectors. The four fixed statuses and literal 39-byte vectors live at `protocol/src/test/resources/golden/handshake-v1.properties`.
