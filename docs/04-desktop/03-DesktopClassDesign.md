# AudioBridge Desktop Class Design

> Runtime: Java 21
> Simulated Renderer status: implemented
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
│   ├── SessionState / SessionEvent
│   ├── SessionMetrics
│   └── SessionException
└── audio
    ├── PcmAudioFormat
    ├── buffer
    │   ├── PcmRingBuffer
    │   └── PcmRingBufferMetrics
    ├── pipeline
    │   ├── AudioPipeline
    │   └── AudioPipelineMetrics
    └── renderer
        ├── AudioRenderer / AudioRendererFactory
        ├── SimulatedAudioRenderer
        ├── RendererConfig / RendererState / RendererMetrics
        ├── PcmRenderCycle
        ├── PcmOutput / DiscardingPcmOutput
        ├── RendererClock / RenderWaitStrategy
        ├── ParkingRenderWaitStrategy / JitterSource
        └── RendererBenchmarkReport
```

UI, native audio, device selection, configuration persistence, and WASAPI
classes remain targets rather than current classes.

## 2. Network classes

`AudioServer` owns the Netty boss/worker groups and listening Channel. Startup
rolls resources back on bind failure; shutdown closes the listener, delegates
client Session shutdown to `SessionManager`, and then stops the EventLoops.

`NettyInitializer` installs `PacketDecoder`, `PacketEncoder`, and one
`AudioChannelHandler` per Channel. The handler remains a packet router:

```text
HANDSHAKE -> AudioSession decision -> HANDSHAKE_RESPONSE write
AUDIO     -> AudioSession -> AudioPipeline
HEARTBEAT -> AudioSession activity
CONTROL   -> AudioSession control policy
```

It creates the Session on activation and removes it on inactivity. For an
accepted handshake it enters `READY`, `writeAndFlush`es `ACCEPTED`, and leaves
the Channel open. For `UNSUPPORTED_AUDIO_FORMAT`, `INVALID_STATE`, or
`SERVER_ERROR`, the `AudioSession` is `FAILED` and its components are stopped;
the handler flushes that response and attaches a CLOSE listener to the write
future. It owns only routing, response serialization inputs, and Channel future
listeners: it never waits, joins, calls `PcmOutput`, or accesses an audio
device. Malformed/unknown-version frames are decoder failures and get no
response. `channelInactive` removes the Session and lets Renderer cleanup
complete asynchronously.

## 3. Session ownership and shutdown

`SessionManager` owns `ChannelId -> ManagedSession(Channel, AudioSession)` and
therefore the client Channels for the lifetime of their Sessions. Its first
`closeAll()` permanently closes Session admission; an `open()` already inside
the admission boundary is published before shutdown takes its snapshot, while
later opens are rejected and their Channels are closed best-effort.
Each `AudioSession` owns its negotiated format, state machine, `AudioPipeline`,
and exactly one `AudioRenderer`. The default factory creates a
`SimulatedAudioRenderer` with stable defaults, no injected jitter, and a
`DiscardingPcmOutput`.

A legal first handshake transitions the Session through negotiation to
`READY`, starts the Pipeline, and starts the Renderer. First legal AUDIO moves
the Session to `STREAMING`. A Renderer-thread failure is posted to the owning
Channel EventLoop and becomes a Pipeline-error Session failure; the Channel is
then closed.

Normal close finishes in `CLOSED`; protocol/Pipeline failure remains `FAILED`.
Both stop the Pipeline and signal Renderer stop idempotently. Renderer stop is
non-blocking and exposes a termination future.

Each managed Session has one shared shutdown completion. Concurrent
`closeAll()` calls and Channel-inactive races reuse that completion and select
one owner for closing. Completion aggregates the Channel close future and
Renderer termination and preserves stop/close/termination failures. Only the
application shutdown boundary may wait; EventLoop tasks never call `join` or
block on those futures.

`SessionMetrics` composes Session state/activity/error counters with immutable
Pipeline and Renderer snapshots.

## 4. Audio pipeline and buffer classes

`PcmAudioFormat` is immutable. The only accepted format is PCM 48000 Hz,
stereo, signed 16-bit little-endian, with a four-byte sample frame.

`AudioPipeline` validates decoded packet metadata/alignment, owns the fixed
RingBuffer, and exposes non-waiting reads plus immutable metrics. It does not
depend on Netty or platform APIs. A non-waiting shared lifecycle lock guards
packet acceptance; exclusive lifecycle operations prevent writes after a
completed stop/reset.

`PcmRingBuffer` owns one fixed `byte[]` and uses a non-fair `tryLock`. It
supports aligned wraparound without temporary arrays, drops oldest complete
frames on overflow, drops a complete incoming write on producer contention,
and returns zero on consumer contention. Default capacity is 19200 bytes
(100 ms).

## 5. Renderer classes

`AudioRenderer` defines idempotent `start`, asynchronous `stop`, shared
`termination`, and `metrics`. `AudioRendererFactory` lets Session tests inject
controllable implementations while production constructs one Renderer per
Session.

`RendererConfig.stableDefault()` defines a 480-frame/1920-byte/10 ms period,
2880-frame/11520-byte/60 ms prebuffer, stable rebuffer-on-underflow, and bounded
parking slices. Configuration validation rejects a prebuffer larger than the
19200-byte Pipeline capacity.

`PcmRenderCycle` owns one reusable period array. It waits for the prebuffer
threshold without consuming PCM, reads one period while running, zero-fills
missing bytes, and re-enters prebuffering after underflow in stable mode. The
cycle always sends exactly 1920 bytes to `PcmOutput`.

`SimulatedAudioRenderer` owns one named platform thread and schedules using
absolute monotonic deadlines. It advances one period when on time and
reanchors after a full-period miss rather than performing burst catch-up.
`JitterSource` affects only the wait deadline. `ParkingRenderWaitStrategy`
parks in bounded slices and rechecks stop/interrupt.

`DiscardingPcmOutput` is the current headless sink. It proves consumption and
lifecycle behavior but does not play audio. `PcmOutput` is the intended
platform-isolation seam for a future WASAPI backend.

`RendererMetrics` reports lifecycle, cycle/byte/silence/underflow/rebuffer,
deadline, occupancy, timestamp, and failure information.
`RendererBenchmarkReport` formats explicitly supplied bounded snapshots; it
does not sample the JVM or allocate on the render path.

## 6. Dependency and thread rules

```text
Netty EventLoop -> SessionManager -> AudioSession -> AudioPipeline -> PcmRingBuffer
                                              |
                                              +-> dedicated Renderer -> PcmOutput
```

- Protocol decode and packet routing execute on the Netty EventLoop.
- One Renderer thread consumes each successfully negotiated Session Pipeline.
- Network code does not call JavaFX, JNA, WASAPI, or a device backend.
- Render cycles do not wait for PCM, log per period, or allocate temporary PCM
  arrays.
- Lifecycle cleanup and stop are idempotent; EventLoop code only signals stop.
- Server shutdown may wait only outside a Channel EventLoop.

## 7. Deferred classes and capabilities

`WasapiOutput`/native client/device enumeration, JavaFX UI, Android capture and
sender, UDP Discovery, DISCONNECT, heartbeat acknowledgement/timeout, and
automatic reconnection are deliberately absent. `HANDSHAKE_RESPONSE` is
implemented as the Android baseline; Protocol v1 is otherwise not frozen.
