# AudioBridge Protocol Specification

> Version: v1.0 draft
> Wire version: `1`
> Last audited: 2026-07-27

## 1. Scope

AudioBridge v1 uses TCP for session messages. UDP discovery is an architectural target but is not implemented. Only `HANDSHAKE`, `AUDIO`, `HEARTBEAT`, and `CONTROL` currently have packet models and codecs.

## 2. Byte order and frame

All integers use big-endian byte order. A TCP frame is:

```text
24-byte header + payloadLength bytes of payload
```

`payloadLength` is the complete message-body length after the header. It never includes the 24-byte header. The maximum complete frame is 65,536 bytes, so the maximum payload is 65,512 bytes.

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

| Value | Name | Codec status |
|---:|---|---|
| `0x01` | DISCOVERY | Reserved; not implemented |
| `0x02` | HANDSHAKE | Implemented |
| `0x03` | AUDIO | Implemented |
| `0x04` | HEARTBEAT | Implemented |
| `0x05` | CONTROL | Implemented |
| `0x06` | DISCONNECT | Reserved; not implemented |

Reserved is not equivalent to supported: receiving `DISCOVERY` or `DISCONNECT` on the current TCP codec is a protocol error.

## 5. Implemented payloads

### HANDSHAKE

Exactly 6 bytes:

| Field | Size |
|---|---:|
| sampleRate | 4 |
| channels | 1 |
| bitDepth | 1 |

The current packet represents the initial audio format. Handshake response status, capability flags and negotiation are not implemented.

### AUDIO

Exactly `11 + pcmLength` bytes:

| Field | Size |
|---|---:|
| sampleRate | 4 |
| channels | 1 |
| frameDuration (milliseconds) | 2 |
| pcmLength | 4 |
| pcmData | `pcmLength` |

For the default 48 kHz, stereo, signed 16-bit little-endian PCM format and a 20 ms frame, `pcmLength` is 3,840 and `payloadLength` is 3,851. The complete TCP frame is 3,875 bytes.

### HEARTBEAT

Zero payload bytes. Its sequence and microsecond timestamp use the common header.

### CONTROL

Exactly one command byte:

| Value | Command |
|---:|---|
| 1 | START |
| 2 | STOP |
| 3 | PAUSE |
| 4 | RESUME |

## 6. TCP stream behavior

TCP does not preserve write boundaries. The decoder retains an incomplete header or payload until the complete frame arrives and emits every complete frame available in a combined read. No payload bytes from one frame may be read as another frame's fields.

## 7. Validation and connection policy

The decoder rejects invalid Magic, unsupported version, unknown or reserved packet type, negative/oversized payload length, incorrect fixed payload length, unknown control command, and mismatched Audio `pcmLength`. These errors make stream resynchronization ambiguous, so the desktop pipeline closes the connection.
