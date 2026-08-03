# AudioBridge Thread Model

> Desktop WASAPI Renderer status: implemented
> Last updated: 2026-07-30

## 1. Desktop execution model

The current Desktop application is headless. Each accepted TCP channel owns a
Session and bounded audio Pipeline. A renderer thread is created only after the
first legal handshake:

```mermaid
flowchart LR
    TCP["TCP socket"] --> EL["Netty Channel EventLoop"]
    EL --> DEC["PacketDecoder"]
    DEC --> HANDLER["AudioChannelHandler"]
    HANDLER --> SESSION["AudioSession / AudioPipeline"]
    SESSION --> RING["Bounded PCM RingBuffer"]
    RING --> WASAPI["Production audiobridge-wasapi-* thread"]
    WASAPI --> ENDPOINT["Default eRender / eMultimedia endpoint"]
    RING -. tests .-> SIM["Simulated audiobridge-render-* thread"]
    SIM -.-> OUTPUT["PcmOutput fake/discard sink"]
```

`PacketDecoder`, handler routing, Session transitions, and outbound handshake
writes run on the Channel EventLoop. Production native calls run only on the
dedicated WASAPI renderer thread. `PcmOutput` is not a production WASAPI seam;
it is used by the simulated renderer and ordinary tests.

## 2. Netty EventLoop responsibilities

The EventLoop performs packet framing/validation, Session routing, handshake
policy, and non-waiting PCM publication into the RingBuffer. It does not wait
for PCM, RingBuffer capacity, renderer readiness, renderer termination, or an
audio event. It never joins a renderer thread and never invokes COM, JNA, or a
WASAPI device interface.

A valid handshake returns a readiness future. `AudioChannelHandler` attaches a
completion callback and explicitly posts completion back through
`ctx.executor().execute(...)`. Only that EventLoop continuation calls
`AudioSession.completeHandshake` and writes `ACCEPTED` or `SERVER_ERROR`.

## 3. Renderer and buffer ownership

The producer and consumer share the fixed 19200-byte/100 ms `PcmRingBuffer`.
Both sides use non-waiting `tryLock` operations: producer contention drops the
complete incoming write; consumer contention behaves as no available PCM;
overflow drops oldest aligned frames. The fixed format is 48000 Hz, stereo,
signed 16-bit little-endian, with four bytes per sample frame.

The production renderer thread is named `audiobridge-wasapi-<sessionId>`. It
owns one `WasapiStream`, all device COM interfaces, both Windows events, and
its MMCSS registration. After `open()` reports the endpoint buffer size, the
renderer allocates its sole endpoint-sized PCM fill array and reuses it for
`PcmBufferFiller` and `stream.write` for the renderer lifetime.
`JnaWasapiStream` owns no PCM scratch array. It instead prepares fixed native
call state, by-reference storage, a reusable native-pointer view, and preboxed
frame arguments while opening the stream. Its acquisition order is:

```text
CoInitializeEx(MTA)
  -> render event (auto-reset)
  -> stop event (manual-reset)
  -> IMMDeviceEnumerator
  -> default eRender/eMultimedia IMMDevice
  -> IAudioClient3
  -> IAudioRenderClient
  -> MMCSS "Audio" registration
```

Normal close stops `IAudioClient` if it started, then releases resources in
reverse ownership order: MMCSS, render client, audio client, endpoint,
enumerator, stop event, render event, and finally `CoUninitialize`. Partial
startup uses the same reverse stack. COM apartment close and MMCSS unregister
are owner-thread checked. Another thread may only signal the published stop
event; it cannot close or operate the native stream.

## 4. Event-driven render cycle

The renderer initializes an `IAudioClient3` shared stream with
`AUDCLNT_STREAMFLAGS_EVENTCALLBACK`, the exact fixed PCM format, and the
endpoint's default shared engine period. After priming the endpoint buffer with
silence and successfully calling native `Start`, readiness completes.

The loop waits on the render and stop events. For each audio-ready event it
computes writable frames as `bufferFrames - currentPadding`, fills that exact
range from the bounded Pipeline, zero-fills missing bytes, and uses the WASAPI
silent flag only when the whole range is silent. The stable prebuffer is 2880
frames/11520 bytes/60 ms; an underflow returns to prebuffering. This alone
prevents a current sub-50 ms end-to-end claim.

Normal service passes allocate no project-owned per-event PCM array or native
call container. JNA 5.19.1's supported public `Function.invokeInt` API still
clones its fixed argument arrays; the measured residual is 120 bytes per event
(88 for padding/GetBuffer/ReleaseBuffer and 32 for the cached Windows wait).

The simulated renderer remains available for deterministic and extended tests.
It owns `audiobridge-render-<sessionId>`, uses a configured 480-frame/10 ms
period, and writes complete periods to an injected `PcmOutput`.

## 5. Readiness, failure, and shutdown

- Startup success linearizes only after native `IAudioClient.Start` returns.
  The Session remains `NEGOTIATING` and sends no response before that point.
- Native startup/open/prime/start failure completes readiness exceptionally;
  the EventLoop transitions the Session to `FAILED`, writes `SERVER_ERROR`, and
  closes after the response write.
- A failure after accepted startup is reported by the renderer to
  `SessionManager`. The manager hands it to the owning EventLoop, moves the
  Session to `FAILED`, removes it, and closes the Channel.
- `stop()` is idempotent and asynchronous. It sets a stop request and signals
  the manual-reset stop event. Application/server shutdown is the only boundary
  allowed to wait for the aggregate Channel-close and renderer-termination
  completion.

Tests use bounded futures/joins, `RendererMetrics.threadAlive == false`, and
named-thread enumeration to prove their `audiobridge-wasapi-*` and
`audiobridge-render-*` threads have exited. Native/unit cleanup evidence covers
the owned COM interfaces and handles along these paths; it is not proof of
OS-wide leak absence.

## 6. Deferred thread behavior

JavaFX, Android capture/sending, UDP Discovery, heartbeat timeout scheduling,
automatic reconnection, device picker/hot switch, retry/fallback, exclusive
mode, and resampling remain unimplemented. There is no implemented audio-device
notification or recovery thread.
