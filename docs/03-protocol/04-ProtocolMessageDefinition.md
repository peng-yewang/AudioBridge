# AudioBridge Protocol Message Definitions

> Wire version: `1`
> Last audited: 2026-07-27

Every implemented message uses the common 24-byte header defined in `02-PacketStructure.md`.

## HANDSHAKE (`0x02`)

Current payload:

```text
sampleRate:i32 | channels:u8 | bitDepth:u8
```

Payload length is exactly 6. The current model establishes the sender's PCM format. Request/response roles, acceptance status, server version and capability negotiation remain future work.

## AUDIO (`0x03`)

Current payload:

```text
sampleRate:i32
channels:u8
frameDuration:i16
pcmLength:i32
pcmData:byte[pcmLength]
```

Payload length is exactly `11 + pcmLength`, and `pcmLength` must equal the bytes remaining after the metadata. PCM samples are lossless signed 16-bit little-endian data under the current audio format design.

## HEARTBEAT (`0x04`)

Payload length is exactly 0. The common header timestamp is the heartbeat timestamp; it is not duplicated in the payload. Heartbeat request/ack semantics and timeout scheduling are not implemented yet.

## CONTROL (`0x05`)

Payload length is exactly 1.

```text
1 START
2 STOP
3 PAUSE
4 RESUME
```

Unknown values are protocol errors.

## Reserved messages

`DISCOVERY (0x01)` and `DISCONNECT (0x06)` reserve their numeric identifiers only. There are no Java packet classes, payload schemas, encoder branches, or decoder outputs for them in the audited implementation.

Discovery is intended to use UDP broadcast, so its final datagram framing must be specified before implementation. Disconnect needs a reason-code schema and graceful session behavior before implementation. Until then, receiving either reserved type is rejected explicitly.
