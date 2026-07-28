# AudioBridge Packet Structure

> Wire version: `1`
> Last audited: 2026-07-27

## Binary layout

All values are big-endian except the PCM samples inside `pcmData`, which are currently signed 16-bit little-endian audio samples.

```text
0               2 3 4               12              20              24
+---------------+-+-+----------------+----------------+----------------+
| Magic (AB55)  |V|T| Sequence (u64) |Timestamp (u64) |PayloadLen (i32)|
+---------------+-+-+----------------+----------------+----------------+
| Payload: exactly payloadLength bytes                               ...
+-----------------------------------------------------------------------+
```

The header is exactly 24 bytes. `payloadLength` counts every byte after the header, including message-specific metadata such as Audio's sample rate and `pcmLength` field.

## Size limits

| Item | Limit |
|---|---:|
| Header | 24 bytes |
| Complete frame | 65,536 bytes |
| Payload | 65,512 bytes |
| Audio PCM data | 65,501 bytes (`65512 - 11`) |

Negative lengths and values above the payload limit are invalid immediately; the decoder does not wait for those payloads or allocate from them.

## Implemented payload sizes

| Packet | Payload length |
|---|---:|
| HANDSHAKE | 6 |
| AUDIO | `11 + pcmData.length` |
| HEARTBEAT | 0 |
| CONTROL | 1 |

`DISCOVERY` and `DISCONNECT` type values are reserved but have no payload model or codec yet.

## Java contract

`PacketHeader` owns the shared constants and validates constructed payload lengths. `PacketEncoder` independently derives the number of bytes it will write and rejects a header/encoded-length mismatch. `PacketDecoder` slices exactly one declared payload before message parsing, so a malformed message cannot consume fields from the next TCP frame.
