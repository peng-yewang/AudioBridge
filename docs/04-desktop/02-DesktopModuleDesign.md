# AudioBridge Desktop Module Design

> Platform: Windows 10+
> Runtime: Java 21
> Last updated: 2026-07-29

## 1. Implemented source layout

```text
desktop-app/src/main/java/io/audiobridge/desktop
├── application
│   ├── AudioBridgeApplication
│   └── ApplicationContext
├── network
│   ├── AudioServer
│   └── NettyInitializer
├── handler
│   └── AudioChannelHandler
├── session
│   ├── SessionManager / AudioSession
│   ├── SessionState / SessionEvent / SessionMetrics
│   └── HandshakeProgress / PendingHandshake / HandshakeDecision
└── audio
    ├── PcmAudioFormat
    ├── buffer
    │   └── PcmRingBuffer / PcmRingBufferMetrics
    ├── pipeline
    │   └── AudioPipeline / AudioPipelineMetrics
    ├── renderer
    │   ├── AudioRenderer / AudioRendererFactory
    │   ├── PcmBufferFiller
    │   ├── SimulatedAudioRenderer
    │   └── PcmOutput / DiscardingPcmOutput
    └── wasapi
        ├── WasapiAudioRenderer / WasapiAudioRendererFactory
        ├── WasapiStream / JnaWasapiStream / JnaWasapiStreamFactory
        ├── IAudioClient3/IAudioRenderClient/IMMDevice wrappers
        └── COM, event, MMCSS, format, config, and resource helpers
```

JavaFX, configuration persistence, device-management UI, Android, and UDP
Discovery packages are not implemented.

## 2. Module responsibilities

### Application

`AudioBridgeApplication` validates the optional TCP port, builds
`ApplicationContext`, installs the shutdown hook, and starts the headless
server. Public composition selects WASAPI; an internal constructor accepts an
`AudioRendererFactory` for tests.

### Network and handler

`AudioServer` owns bind/start/stop and Netty resources. `NettyInitializer`
installs protocol codecs plus `AudioChannelHandler`. The handler routes packets,
observes asynchronous renderer readiness, posts completion onto the Channel
EventLoop, writes `HANDSHAKE_RESPONSE`, and coordinates fail-and-close. It has
no native dependency.

### Session

`SessionManager` owns Channel-to-Session publication, admission, renderer
failure handoff, and aggregate shutdown. `AudioSession` owns negotiated format,
state, Pipeline, exactly one renderer, and metrics. Startup failure is a
`SERVER_ERROR`; runtime renderer failure is a Pipeline failure and Channel
close.

### Audio core

`AudioPipeline` validates fixed PCM packets and owns one bounded
`PcmRingBuffer`. `PcmBufferFiller` implements shared prebuffer/read/zero-fill
policy without depending on a native stream. Its stable prebuffer is 60 ms.

`SimulatedAudioRenderer` and `PcmOutput` are the deterministic/extended test
path. The public application does not use `PcmOutput` for production playback.

### WASAPI native isolation

`WasapiAudioRenderer` owns the dedicated `audiobridge-wasapi-*` thread and
asynchronous readiness/lifecycle. `JnaWasapiStreamFactory` selects the default
`eRender`/`eMultimedia` endpoint and initializes event-driven shared-mode
`IAudioClient3` at the default engine period. `JnaWasapiStream` owns native
event waiting, padding, render-buffer copy/release, start/stop, and reverse
cleanup. JNA/JNA Platform version is 5.19.1.

## 3. Dependency direction

```text
application -> network -> handler -> session -> audio pipeline/buffer
                                           \-> AudioRenderer interface
                                                \-> wasapi production backend
                                                \-> simulated test backend
protocol ------------------------------------------------^ packet models
```

Rules:

- network code does not call JNA/WASAPI;
- native code does not route packets or access Channels;
- the Pipeline is platform independent;
- native interfaces and handles are renderer-thread confined;
- only application/server shutdown may synchronously await termination.

## 4. Production and test composition

| Composition | Renderer | Device access |
|---|---|---|
| Public `ApplicationContext` | `WasapiAudioRenderer` | Yes, after legal handshake only |
| Ordinary Session/handler tests | controllable/fake/simulated | No |
| `SessionManager()` low-level default | simulated + `DiscardingPcmOutput` | No |
| `wasapiIntegrationTest` | real JNA WASAPI | Yes, opt-in |
| `desktopExtendedTest` | simulated + validating output | No |

## 5. Fixed contracts

- Windows 10 or later and Java 21.
- PCM 48000 Hz, stereo, signed 16-bit little-endian; no resampler.
- Shared event-driven WASAPI; no exclusive-mode branch.
- Default multimedia render endpoint; no picker/hot switch/retry/fallback.
- `ACCEPTED` only after native start.
- 19200-byte bounded Pipeline and 11520-byte/60 ms stable prebuffer.
- No current claim of sub-50 ms end-to-end latency.

## 6. Deferred modules

JavaFX/UI, user-selectable devices, default-device notification/hot switch,
native retry policy, exclusive mode, resampler/format conversion, Android
capture/sending, UDP Discovery, heartbeat timeout/ack, automatic reconnect, and
final measured latency tuning remain deferred.
