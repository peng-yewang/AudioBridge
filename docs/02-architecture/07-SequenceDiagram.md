# AudioBridge System Sequence Diagram

> Version: v1.0 draft
> Last audited: 2026-07-28

## Implemented Desktop handshake

```mermaid
sequenceDiagram
    participant A as Android
    participant H as AudioChannelHandler (EventLoop)
    participant S as SessionManager / AudioSession
    participant R as Renderer
    A->>H: HANDSHAKE (0x02, version 1)
    H->>S: route and decide
    alt ACCEPTED
        S->>S: start components; READY
        H->>A: writeAndFlush HANDSHAKE_RESPONSE (0x07, ACCEPTED)
        Note over A,H: Channel stays open; Android then may send AUDIO
    else rejected
        S->>S: FAILED; signal component stop
        H->>A: writeAndFlush HANDSHAKE_RESPONSE (rejection)
        H->>H: CLOSE listener after write future
    end
    H->>S: channelInactive
    S->>S: remove session; finish asynchronous renderer cleanup
```

`HANDSHAKE_RESPONSE` has a 15-byte payload and 39-byte complete frame. Its status is `00` ACCEPTED, `01` UNSUPPORTED_AUDIO_FORMAT, `02` INVALID_STATE, or `03` SERVER_ERROR; its format fields are fixed at 48000 Hz / 2 / 16-bit.

## Decoder boundary

```mermaid
sequenceDiagram
    participant A as Android
    participant D as PacketDecoder
    participant H as AudioChannelHandler
    A->>D: malformed or unknown-version frame
    D-->>H: CorruptedFrameException
    H->>A: close (no response)
```

Only decoded version-1 handshake requests reach `AudioSession` and receive a response. Android must wait for ACCEPTED before AUDIO. `HANDSHAKE_RESPONSE` is Desktop-to-Android only; Android sending one is a protocol failure.

## Deferred sequences

UDP discovery, DISCONNECT, heartbeat acknowledgement/timeout, reconnect, flow control, and native WASAPI playback remain unimplemented. The diagram intentionally specifies no ACK, timeout, or reconnect sequence for them.
