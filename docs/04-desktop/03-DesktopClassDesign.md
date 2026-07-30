# AudioBridge Desktop Class Design

> Runtime: Java 21
> Desktop WASAPI Renderer status: implemented
> Last updated: 2026-07-30

## 1. Application and network classes

`ApplicationContext` is the composition root. Public constructors configure
`WasapiAudioRendererFactory(WasapiRendererConfig.stableDefault(),
JnaWasapiStreamFactory)`. Its internal constructor accepts a fake factory for
device-independent tests. `initialize()` creates `SessionManager` and
`AudioServer`; it does not open COM or an endpoint.

`AudioServer` owns the Netty boss/worker groups and listening Channel. Startup
rolls resources back on bind failure. Shutdown closes the listener, awaits the
Session manager's aggregate completion at the application boundary, and then
terminates EventLoops.

`AudioChannelHandler` routes decoded packets. A `PendingHandshake` readiness
callback is handed to `ctx.executor()` before it calls
`SessionManager.completeHandshake` and writes a response. The handler never
waits, joins, accesses a device, or calls JNA.

## 2. Session classes

`SessionManager` owns `ChannelId -> ManagedSession(Channel, AudioSession)`,
Session admission, EventLoop handoff for renderer failures, Channel close, and
aggregate renderer termination. Concurrent close and inactive paths reuse the
same completion and preserve the first ordered failures.

`AudioSession` owns state, fixed negotiated format, one `AudioPipeline`, and one
`AudioRenderer`. `onHandshake` validates format, starts Pipeline and renderer,
and returns either an immediate `HandshakeDecision` or a `PendingHandshake`.
`completeHandshake` accepts only the recorded sequence while `NEGOTIATING`.

Native startup failure becomes `SERVER_ERROR` and `FAILED`; runtime renderer
failure after acceptance becomes a Pipeline error, `FAILED`, and Channel close.
Normal inactive shutdown ends in `CLOSED`.

## 3. Audio core classes

`PcmAudioFormat.DESKTOP_PCM` is fixed at 48000 Hz, two channels, signed 16-bit
little-endian, four bytes per frame.

`AudioPipeline` validates packets and owns a fixed `PcmRingBuffer`. Producer and
consumer operations are non-waiting. The RingBuffer owns one 19200-byte array,
drops oldest aligned frames on overflow, and never grows.

`PcmBufferFiller` implements reusable renderer fill policy: 2880-frame/60 ms
prebuffer, exact requested byte range, zero-filled suffix, underflow metrics,
and stable rebuffering. It does not own scheduling or native resources.

`SimulatedAudioRenderer` owns `audiobridge-render-*` and uses
`RendererConfig.stableDefault()` at 480 frames/10 ms. It writes to `PcmOutput`;
`DiscardingPcmOutput` is a simulation-only sink.

Its monotonic schedule uses absolute deadlines. An on-time cycle advances by
exactly one period; a wake-up at least one full period late records one miss and
reanchors to `now + period`, with no burst catch-up reads. Injected jitter
changes only the wait deadline, never period bytes. Parking is sliced by the
configured maximum so every slice rechecks stop and interrupt state.

## 4. WASAPI renderer classes

`WasapiAudioRendererFactory` constructs one renderer per Session.
`WasapiAudioRenderer` owns `audiobridge-wasapi-<sessionId>`, readiness,
termination, one `PcmBufferFiller`, one endpoint-sized scratch array, and the
complete `WasapiStream` lifecycle.

`WasapiRendererConfig.stableDefault()` supplies a 480-frame target and a
2880-frame prebuffer. The native stream uses the endpoint's reported default
shared engine period and buffer size; renderer metrics record both.

`WasapiStream` is the thread-confined native contract. All methods except
`signalStop()` run on the renderer thread that opened it.
`JnaWasapiStreamFactory`:

1. initializes an MTA COM apartment;
2. creates render and manual-reset stop events;
3. creates `IMMDeviceEnumerator` and selects default `eRender`/`eMultimedia`;
4. activates `IAudioClient3`;
5. queries the default shared engine period;
6. initializes fixed-format shared event-driven audio and sets the event handle;
7. gets the endpoint buffer and `IAudioRenderClient`;
8. primes silence and registers the thread for MMCSS `Audio`.

`JnaWasapiStream` pairs `GetBuffer`/`ReleaseBuffer`, copies only non-silent PCM,
waits on render/stop events, and closes on its owner thread. `NativeResourceStack`
releases MMCSS, COM interfaces, event handles, and the COM apartment in reverse
order, aggregating cleanup failures.

## 5. Metrics and failure behavior

`RendererMetrics` distinguishes `RendererBackend.WASAPI` from `SIMULATED` and
reports state, thread liveness, engine period, endpoint buffer, fill counts,
bytes, underflow/rebuffer state, occupancy, timestamps, and failure reason.

WASAPI readiness completes only after native `start()`. Before that, failure is
reported through the readiness future. After that, failure goes through the
renderer failure listener to `SessionManager`, which transfers state/Channel
work to the owning EventLoop.

## 6. Deferred classes and capabilities

No classes currently implement JavaFX, configuration persistence, device
picker/hot switch, endpoint retry/fallback, exclusive mode, resampling, Android
capture/sending, UDP Discovery, heartbeat timeout/ack, or automatic reconnect.
The stable 60 ms prebuffer prevents a present sub-50 ms end-to-end claim.
