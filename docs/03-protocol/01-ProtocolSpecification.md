# AudioBridge Protocol Specification

> Version: v1.0 draft
> Wire version: `1`
> Last audited: 2026-08-13

## 1. Scope

AudioBridge v1 uses TCP for session messages. UDP discovery is an architectural target and is not implemented. `HANDSHAKE`, `HANDSHAKE_RESPONSE`, `AUDIO`, `HEARTBEAT`, and `CONTROL` have packet models and codecs. The Android sender currently emits only `HANDSHAKE` and `AUDIO`; heartbeat acknowledgement/timeout and `DISCONNECT` remain absent. Protocol v1 as a whole remains a draft.

## 2. Byte order and frame

All integers use big-endian byte order. A TCP frame is `24-byte header + payloadLength` payload bytes. `payloadLength` excludes the header. A complete frame is at most 65,536 bytes, so payload is at most 65,512 bytes.

## 3. Header

| Offset | Size | Field | Meaning |
|---:|---:|---|---|
| 0 | 2 | Magic | `0xAB55` |
| 2 | 1 | Version | `1` |
| 3 | 1 | Type | Packet type |
| 4 | 8 | Sequence | Sender-assigned packet sequence |
| 12 | 8 | Timestamp | Sender timestamp in microseconds |
| 20 | 4 | Payload Length | Entire payload size, `0..65512` |

## 4. Packet types

| Value | Name | Direction | Codec status |
|---:|---|---|---|
| `0x01` | DISCOVERY | Reserved | Not implemented |
| `0x02` | HANDSHAKE | Android-to-Desktop | Implemented |
| `0x03` | AUDIO | Android-to-Desktop | Implemented |
| `0x04` | HEARTBEAT | Android-to-Desktop | Implemented; acknowledgement/timeout not implemented |
| `0x05` | CONTROL | Android-to-Desktop | Implemented |
| `0x06` | DISCONNECT | Reserved | Not implemented |
| `0x07` | HANDSHAKE_RESPONSE | Desktop-to-Android | Implemented |

Reserved is not supported: receiving `DISCOVERY` or `DISCONNECT` on current TCP codec is a protocol error.

## 5. Implemented payloads

| Packet | Payload length |
|---|---:|
| HANDSHAKE | 6 |
| HANDSHAKE_RESPONSE | 15 |
| AUDIO | `11 + pcmLength` |
| HEARTBEAT | 0 |
| CONTROL | 1 |

### HANDSHAKE

The Android-to-Desktop payload is `sampleRate:i32 | channels:u8 | bitDepth:u8`.
The current sender writes sequence 1 and canonical `48000/2/16`. A decoded
version-1 handshake produces an independent Desktop response. The six request
payload bytes are never reused as a response. Android waits for a correlated
`ACCEPTED` response before starting capture or sending AUDIO.

### HANDSHAKE_RESPONSE

The Desktop-to-Android response is exactly 15 bytes; its complete frame is exactly 39 bytes.

| Frame offset | Size | Field | Wire type | Required value / meaning |
|---:|---:|---|---|---|
| 24 | 8 | requestSequence | `u64` | Sequence from triggering `HANDSHAKE` |
| 32 | 1 | status | `u8` | Fixed status below |
| 33 | 4 | serverSampleRate | `i32` | `48000` |
| 37 | 1 | serverChannels | `u8` | `2` |
| 38 | 1 | serverBitDepth | `u8` | `16` |

| Value | Status | Desktop action |
|---:|---|---|
| `0x00` | ACCEPTED | Enter `READY`; keep channel open |
| `0x01` | UNSUPPORTED_AUDIO_FORMAT | Fail and close after response write |
| `0x02` | INVALID_STATE | Fail and close after response write |
| `0x03` | SERVER_ERROR | Fail and close after response write |

The response header uses type `0x07`, version `1`, and payload length `15`. Canonical frames are at `protocol/src/test/resources/golden/handshake-v1.properties`.

### AUDIO

The payload is `sampleRate:i32 | channels:u8 | frameDuration:i16 | pcmLength:i32 | pcmData`. It is exactly `11 + pcmLength` bytes. `frameDuration` is milliseconds. The current Android sender/session policy fixes 48 kHz, stereo, signed 16-bit little-endian PCM, `frameDuration=20`, 960 sample frames, `pcmLength=3840`, and a 3,875-byte complete frame. The platform-neutral codec validates structure and internal lengths; it does not impose this canonical sender cadence on every structurally valid Wire AUDIO frame.

### HEARTBEAT and CONTROL

`HEARTBEAT` has zero payload bytes. `CONTROL` has one command byte: `1` START, `2` STOP, `3` PAUSE, `4` RESUME. Heartbeat acknowledgement/timeout behavior remains unimplemented.

## 6. TCP stream and compatibility behavior

TCP does not preserve write boundaries. The decoder retains incomplete data and emits every complete frame available; no payload may read into a later frame.

The shared decoder rejects invalid Magic, unsupported version, unknown or reserved type, negative/oversized payload, wrong fixed length, unknown handshake-response status, unknown control command, and Audio length mismatch. Session/audio layers separately enforce negotiated format and current canonical cadence. The Desktop receiver treats any post-handshake AUDIO whose `frameDuration` is not `20` or whose PCM payload is not exactly `3840` bytes as a protocol error and closes that client; this semantic close policy is deliberately outside `PacketCodec`. Malformed frames and unsupported/unknown wire versions receive no response and the desktop closes the connection. `HANDSHAKE_RESPONSE` is written only after a decoded, version-1 `HANDSHAKE` reaches session policy.

`common` and `protocol` target Java 17 and are Android-safe. `protocol-netty`
targets Java 21 and contains only the Desktop Netty adapters, which delegate
complete payload framing to `PacketCodec`. Android therefore packages neither
Netty nor Desktop/JNA/JavaFX dependencies.
