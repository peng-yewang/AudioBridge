# AudioBridge Network Architecture

> Version: v1.0 draft
> Last audited: 2026-07-28

AudioBridge uses TCP between the Android sender and Desktop receiver. The implemented Android baseline is the version-1 handshake: Android sends `HANDSHAKE (0x02)` and Desktop returns `HANDSHAKE_RESPONSE (0x07)`. The exact wire definition is in `docs/03-protocol`.

## Transport and ownership

```text
Android sender -- TCP --> Netty EventLoop / AudioChannelHandler
                               -> SessionManager -> AudioSession -> AudioPipeline
                                                               -> Renderer -> PcmOutput
```

The Netty EventLoop decodes and routes packets. `AudioChannelHandler` owns only routing, construction of response serialization inputs, and Channel future listeners. It never waits, joins, or calls `PcmOutput` (or any native audio API). Renderer work and asynchronous termination remain outside the EventLoop.

## Implemented handshake lifecycle

```text
HANDSHAKE decoded
  -> AudioSession decision
  -> ACCEPTED: READY + writeAndFlush + keep open
  -> rejection: FAILED + stop components + writeAndFlush + CLOSE listener
  -> channelInactive: remove Session + finish asynchronous Renderer cleanup
```

The response mirrors the request sequence and always carries the canonical Desktop PCM format: 48,000 Hz, 2 channels, 16-bit. The response is type `0x07`, payload length 15, complete frame length 39. Android must wait for `ACCEPTED` before AUDIO. A decoded `HANDSHAKE_RESPONSE` from Android violates direction and fails the session.

Malformed frames, unknown packet types, and unsupported/unknown wire versions are rejected by the decoder with no response; the channel is closed. Only a decoded version-1 handshake reaches the response decision path.

## Target capabilities not implemented

UDP DISCOVERY and TCP DISCONNECT remain reserved. Flow-control feedback, heartbeat acknowledgement/timeout scheduling, and automatic reconnection are design targets only. They must not be inferred from the implemented handshake lifecycle; Protocol v1 remains a draft outside the implemented handshake subset.
