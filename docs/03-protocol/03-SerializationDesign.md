# AudioBridge Serialization Design

> Last audited: 2026-08-13

## Module boundary

- `protocol` (Java 17) owns platform-neutral packet models and `PacketCodec`,
  which reads/writes complete frames through `java.nio.ByteBuffer`.
- `protocol-netty` (Java 21) owns `PacketEncoder extends
  MessageToByteEncoder<Packet>` and `PacketDecoder extends
  ByteToMessageDecoder`; both delegate complete-frame work to `PacketCodec`.
- `desktop-app` depends on both modules. `android-app` depends only on
  platform-neutral shared modules and therefore ships no Netty, JNA, or JavaFX.

The Netty implementation frames directly in `PacketDecoder`; it does not
install a separate `LengthFieldBasedFrameDecoder`.

## Encoding

The neutral codec derives payload length from one of five implemented packet
models:

| Packet | Derived payload length |
|---|---:|
| AUDIO | `11 + pcmData.length` |
| HANDSHAKE | `6` |
| HANDSHAKE_RESPONSE | `15` |
| HEARTBEAT | `0` |
| CONTROL | `1` |

The derived value must equal `packet.header().payloadLength()`. Unsupported
classes are rejected rather than emitting an ambiguous frame.
`HANDSHAKE_RESPONSE` serializes its own fixed 15-byte payload: request sequence,
status, then canonical `48000/2/16` format. It is not a reinterpretation or
reuse of the six-byte request.

## Streaming decode and errors

The neutral decoder consumes no source position for an incomplete frame. It
waits for 24 header bytes, validates Magic/version/type/length, waits for the
declared complete frame, parses a slice limited to that payload, consumes exactly
one frame, and leaves trailing bytes for another call. Netty loops over complete
frames, preserving half/sticky-packet behavior.

Neutral malformed input raises `ProtocolCodecException`; the Netty adapter
translates it to `CorruptedFrameException` and the handler closes the connection.
Invalid/malformed frames and unsupported wire versions receive no response:
`HANDSHAKE_RESPONSE` is created only after a decoded version-1 `HANDSHAKE`
reaches the Desktop session decision. Maximum-length checks occur before unsafe
allocation.

Codec validation is structural. In particular, it validates AUDIO metadata
presence and `pcmLength` consistency but does not make Android's canonical
48,000/2/20 ms/3,840-byte policy a global Wire constraint. Sender and Desktop
session/audio code enforce that policy.

## Test contract

Pure protocol tests cover all five models, literal HANDSHAKE and 3,875-byte AUDIO
vectors, incomplete/sticky streams, capacity failures, invalid framing, and
payload mismatches. Netty `EmbeddedChannel` tests prove adapter parity and TCP
half/sticky behavior. A dedicated neutral-codec golden test consumes every
literal key in `protocol/src/test/resources/golden/handshake-v1.properties`:
the six-byte request plus all four 39-byte response statuses, in both decode and
encode directions. The AUDIO vector lives at
`protocol/src/test/resources/golden/audio-v1.properties`.
