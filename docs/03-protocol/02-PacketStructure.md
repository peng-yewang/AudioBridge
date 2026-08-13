# AudioBridge Packet Structure

> Wire version: `1`
> Last audited: 2026-08-13

All values are big-endian except PCM samples, which are signed 16-bit little-endian.

```text
0               2 3 4               12              20              24
+---------------+-+-+----------------+----------------+----------------+
| Magic (AB55)  |V|T| Sequence (u64) |Timestamp (u64) |PayloadLen (i32)|
+---------------+-+-+----------------+----------------+----------------+
| Payload: exactly payloadLength bytes                               ...
+-----------------------------------------------------------------------+
```

The header is 24 bytes. `payloadLength` counts every byte after it.

## Size limits

| Item | Limit |
|---|---:|
| Header | 24 bytes |
| Complete frame | 65,536 bytes |
| Payload | 65,512 bytes |
| Audio PCM data | 65,501 bytes (`65512 - 11`) |

Negative or oversize lengths are invalid before allocation.

## Implemented payload sizes

| Packet | Direction | Payload length |
|---|---|---:|
| HANDSHAKE | Android-to-Desktop | 6 |
| HANDSHAKE_RESPONSE | Desktop-to-Android | 15 |
| AUDIO | Android-to-Desktop | `11 + pcmData.length` |
| HEARTBEAT | Android-to-Desktop | 0 |
| CONTROL | Android-to-Desktop | 1 |

`DISCOVERY` and `DISCONNECT` remain reserved without a payload model or codec.

## Canonical Android AUDIO layout

`frameDuration` is a signed 16-bit field whose unit is milliseconds. The
implemented sender emits exactly:

| Frame offset | Payload offset | Size | Field | Sender value |
|---:|---:|---:|---|---:|
| 24 | 0 | 4 | sampleRate | 48000 |
| 28 | 4 | 1 | channels | 2 |
| 29 | 5 | 2 | frameDuration | 20 ms |
| 31 | 7 | 4 | pcmLength | 3840 |
| 35 | 11 | 3840 | PCM samples | s16LE, stereo |

This normal frame is 3,875 bytes total. These exact values are Android
sender/Desktop session policy. `PacketCodec` itself only requires structurally
consistent AUDIO metadata and PCM length.

## HANDSHAKE_RESPONSE (`0x07`) layout

This implemented Desktop-to-Android message has a 15-byte payload and a 39-byte complete frame.

| Frame offset | Payload offset | Size | Field | Wire type | Value |
|---:|---:|---:|---|---|---|
| 24 | 0 | 8 | requestSequence | `u64` | Original `HANDSHAKE` header sequence |
| 32 | 8 | 1 | status | `u8` | `00` ACCEPTED; `01` UNSUPPORTED_AUDIO_FORMAT; `02` INVALID_STATE; `03` SERVER_ERROR |
| 33 | 9 | 4 | serverSampleRate | `i32` | `48000` |
| 37 | 13 | 1 | serverChannels | `u8` | `2` |
| 38 | 14 | 1 | serverBitDepth | `u8` | `16` |

The header uses version `1`, type `0x07`, and payload length `15`. Encoder/decoder reject non-canonical response formats and non-15-byte response payloads. Golden frames are at `protocol/src/test/resources/golden/handshake-v1.properties`.

## Java contract

`PacketHeader` owns common constants and validates constructed payload length.
The Java 17 `PacketCodec` derives the written payload length, rejects a mismatch,
and slices exactly one payload before parsing so malformed data cannot consume a
following TCP frame. The Java 21 Netty `PacketEncoder`/`PacketDecoder` are
Desktop adapters over that codec.
