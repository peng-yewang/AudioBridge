# AudioBridge Protocol Message Definitions

> Wire version: `1`
> Last audited: 2026-08-13

Every implemented message uses the 24-byte common header in `02-PacketStructure.md`.

## HANDSHAKE (`0x02`)

Android-to-Desktop, payload length 6:

```text
sampleRate:i32 | channels:u8 | bitDepth:u8
```

The request establishes sender PCM format. The implemented Android sender uses
sequence 1 and `48000/2/16`. A decoded version-1 request leads to one independent
Desktop `HANDSHAKE_RESPONSE`; its request correlation is not encoded by reusing
these six request bytes. Android waits for correlated `ACCEPTED` before starting
capture or sending AUDIO.

## HANDSHAKE_RESPONSE (`0x07`)

Desktop-to-Android, payload length 15 and complete frame length 39:

| Frame offset | Field | Wire type | Size | Value |
|---:|---|---|---:|---|
| 24 | requestSequence | `u64` | 8 | Triggering request header sequence |
| 32 | status | `u8` | 1 | `0x00` ACCEPTED; `0x01` UNSUPPORTED_AUDIO_FORMAT; `0x02` INVALID_STATE; `0x03` SERVER_ERROR |
| 33 | serverSampleRate | `i32` | 4 | `48000` |
| 37 | serverChannels | `u8` | 1 | `2` |
| 38 | serverBitDepth | `u8` | 1 | `16` |

On `ACCEPTED`, the Desktop enters `READY`, flushes the response, and keeps TCP open. Every rejection stops session components, enters `FAILED`, flushes its response, then closes from the write future listener. Client-to-Desktop `HANDSHAKE_RESPONSE` is a protocol error. Malformed frames and unsupported wire versions are decoder failures and receive no response. Canonical vectors: `protocol/src/test/resources/golden/handshake-v1.properties`.

## AUDIO (`0x03`)

Android-to-Desktop, payload `sampleRate:i32 | channels:u8 |
frameDuration:i16 | pcmLength:i32 | pcmData:byte[pcmLength]`. Length is
`11 + pcmLength`; `pcmLength` must match remaining payload and `frameDuration`
is expressed in milliseconds. The current sender emits 48,000 Hz, 2 channels,
20 ms, 3,840 PCM bytes, making a 3,875-byte complete frame. PCM samples are
lossless signed 16-bit little-endian. These canonical cadence/format checks are
sender/Desktop session policy; the codec's AUDIO checks remain structural. A
post-handshake frame with any other duration or PCM byte count is rejected by
the current Desktop session as a protocol error and that connection is closed.

## HEARTBEAT (`0x04`) and CONTROL (`0x05`)

`HEARTBEAT` is Android-to-Desktop with zero payload. Heartbeat acknowledgement and timeout scheduling remain unimplemented. `CONTROL` is Android-to-Desktop with one command byte: `1` START, `2` STOP, `3` PAUSE, `4` RESUME. Unknown controls are protocol errors.

## Reserved messages

`DISCOVERY (0x01)` and `DISCONNECT (0x06)` reserve numeric identifiers only; they have no packet classes, payload schemas, encoder branches, or decoder outputs. Discovery's UDP framing, disconnect reason/graceful-session behavior, heartbeat acknowledgement/timeout, and reconnect semantics remain future Protocol v1 draft work.
