# AudioBridge Desktop Class Design

> Runtime: Java 21
> Desktop Audio Core status: implemented
> Last updated: 2026-07-28

## 1. Current package structure

```text
io.audiobridge.desktop
├── application
│   ├── AudioBridgeApplication
│   └── ApplicationContext
├── network
│   ├── AudioServer
│   └── NettyInitializer
├── handler
│   └── AudioChannelHandler
├── session
│   ├── SessionManager
│   ├── AudioSession
│   ├── SessionState
│   ├── SessionEvent
│   ├── SessionMetrics
│   └── SessionException
└── audio
    ├── PcmAudioFormat
    ├── buffer
    │   ├── PcmRingBuffer
    │   └── PcmRingBufferMetrics
    └── pipeline
        ├── AudioPipeline
        └── AudioPipelineMetrics
```

UI, native audio, device selection, renderer, configuration, and jitter-buffer
classes in older diagrams remain targets rather than current classes.

## 2. Network classes

`AudioServer` owns the Netty boss/worker groups and listening channel. Its
startup rolls resources back on bind failure; shutdown closes the listener,
sessions, client channels, and EventLoops idempotently.

`NettyInitializer` installs `PacketDecoder`, `PacketEncoder`, and one
`AudioChannelHandler` per channel.

`AudioChannelHandler` is only a router:

```text
HANDSHAKE -> AudioSession
AUDIO     -> AudioSession -> AudioPipeline
HEARTBEAT -> AudioSession activity
CONTROL   -> AudioSession control policy
```

It creates the session on activation, removes it on inactivity, and marks then
closes failed channels. It never calls an audio device.

## 3. Session classes

`SessionManager` owns `ChannelId -> ManagedSession(Channel, AudioSession)`.
The default per-session buffer capacity is 19200 bytes. Packet routing is by
decoded packet class; an unknown class is a protocol failure.
Server-wide close is enqueued on each owning Channel EventLoop and exposes an
aggregate `CompletableFuture`; only `AudioServer.stop` waits for it from the
application shutdown thread.

`AudioSession` owns the event-driven state machine, negotiated fixed format,
pipeline lifecycle, activity time, error reason, and immutable metrics. State
is observable but cannot be assigned externally.

Normal close finishes in `CLOSED`; protocol/pipeline failure remains `FAILED`.
Both stop the pipeline, and manager removal releases the session graph.

## 4. Audio classes

`PcmAudioFormat` is the immutable format model. The only accepted value is PCM
48000 Hz, two-channel, signed 16-bit little-endian.

`AudioPipeline` validates decoded `AudioPacket` metadata and alignment, owns the
bounded ring buffer, and exposes non-waiting reads plus immutable metrics. It
does not depend on Netty or platform APIs. A non-waiting shared lifecycle lock
guards `accept`; exclusive lifecycle operations prevent writes after a
completed `stop/reset`.

`PcmRingBuffer` is a fixed `byte[]` with a non-fair lock. Normal producer and
consumer methods use `tryLock`, support wraparound without temporary arrays,
drop oldest aligned data on overflow, and account separately for overflow and
lock-contention loss.

## 5. Dependency and thread rules

```text
Netty handler -> SessionManager -> AudioSession -> AudioPipeline -> PcmRingBuffer
```

- Protocol decoding and current packet routing execute on the Netty EventLoop.
- The future renderer reads only through `AudioPipeline`/`PcmRingBuffer`.
- Network code must not depend on JavaFX, JNA, WASAPI, or a renderer.
- Lifecycle cleanup is idempotent.
- Server shutdown may wait only outside a channel EventLoop.

## 6. Deferred classes

`AudioRenderer`, `WasapiRenderer`, `WasapiClient`, device/configuration/UI
classes, jitter buffering, and Android components are deliberately absent in
this phase.
