# AudioBridge M8 WASAPI Output Design

> Status: approved recommended design
> Date: 2026-07-29
> Branch: `feature/wasapi-output`
> Base: merged `develop` commit `4fc1ac7`

## 1. Goal

M8 replaces the production Desktop discard sink with real Windows audio
playback while preserving the existing bounded PCM transport and Session
lifecycle. The implementation targets Windows 10 or later, Java 21, JNA, and
WASAPI shared mode. It must play the Wire v1 Desktop format exactly as received:
PCM 48000 Hz, stereo, signed 16-bit little-endian, with a four-byte sample
frame.

The milestone is complete when a successfully negotiated Desktop Session can
open the default Windows multimedia render endpoint, write event-driven PCM to
it, stop without leaking COM/Kernel resources, and turn native initialization
or runtime failures into deterministic Session cleanup.

## 2. Scope and non-goals

### In scope

- Windows 10+ runtime guard.
- JNA 5.19.1 and the JNA platform library.
- Default `eRender` / `eMultimedia` endpoint only.
- `IAudioClient3` shared-mode, event-driven rendering.
- Fixed 48000/2/16 PCM `WAVEFORMATEX` validation.
- Dedicated Renderer-thread ownership of COM and WASAPI objects.
- Asynchronous handshake completion so `ACCEPTED` is sent only after the
  native stream is running.
- Existing 60 ms startup/rebuffer threshold and 100 ms bounded Pipeline.
- Runtime metrics for backend, engine period, endpoint-buffer size, PCM,
  silence, underflow, occupancy, lifecycle, and failure reason.
- Device-independent unit tests and an opt-in Windows native integration task.
- Documentation and CurrentStatus synchronization.

### Out of scope

- JavaFX, device picker, per-device persistence, or volume controls.
- Default-device notification or seamless device switching.
- Automatic native stream restart after device invalidation.
- WASAPI exclusive mode, spatial audio, loopback capture, ASIO, or resampling.
- Android capture/sender, UDP Discovery, reconnect, heartbeat timeout, and
  end-to-end latency tuning.
- Multiple AudioBridge streams mixed inside the application. Separate Sessions
  may open separate shared-mode streams and Windows performs system mixing.

If the selected endpoint disappears, becomes invalid, or rejects the fixed
format, the affected Session fails and its Channel closes. A new connection is
required after the environment is corrected.

## 3. Chosen architecture

The production path uses a dedicated event-driven Renderer rather than placing
WASAPI inside the existing one-method `PcmOutput.write()` seam:

```text
Netty EventLoop
    -> AudioSession / AudioPipeline
    -> bounded PcmRingBuffer

dedicated audiobridge-wasapi-<sessionId> thread
    -> reusable PCM fill policy
    -> JNA WASAPI stream
    -> default Windows multimedia render endpoint
```

`SimulatedAudioRenderer` remains the deterministic, platform-independent test
and benchmark implementation. Its Java deadline clock is not layered on top of
WASAPI. `WasapiAudioRenderer` instead follows the event cadence selected by the
Windows audio engine, avoiding two independent clocks and avoiding writes that
do not match actual endpoint-buffer availability.

The existing `PcmOutput` and `DiscardingPcmOutput` remain simulation-only
components. Documentation must stop describing `PcmOutput.write()` as a
sufficient native lifecycle boundary.

## 4. Component boundaries

### 4.1 `AudioRenderer`

`AudioRenderer.start()` changes from `void` to an idempotent shared
`CompletableFuture<Void>`. For the simulated Renderer, the future completes
immediately after its thread is successfully started. For the WASAPI Renderer,
it completes only after COM initialization, endpoint activation, stream
initialization, event registration, initial silent buffer priming, MMCSS
registration, and `IAudioClient::Start` all succeed.

`stop()` remains idempotent, non-waiting, and returns the shared termination
future. `termination()` completes only after the Renderer thread has released
all owned resources. Netty code never joins either future.

### 4.2 Shared PCM fill policy

The buffering/prebuffer/underflow logic currently embedded in
`PcmRenderCycle` is extracted into a public final reusable unit in the
`audio.renderer` package so both the simulated and WASAPI Renderer packages can
use it. Its API remains narrowly scoped to Renderer fill/lifecycle/metrics
operations. Its hot method fills a caller-owned aligned byte range and returns
the number of real PCM bytes read. It:

- never waits for Pipeline data;
- never allocates a result object or temporary `byte[]` per cycle;
- leaves Pipeline data untouched while prebuffering;
- zero-fills the entire requested range during prebuffering;
- zero-fills only the missing suffix after a short read;
- returns to prebuffering after underflow when stable mode is enabled; and
- owns the shared PCM, silence, underflow, rebuffer, and occupancy counters.

`PcmRenderCycle` delegates to this unit with its fixed simulated period.
`WasapiAudioRenderer` delegates with the current frame count reported writable
by WASAPI. Each Renderer owns one reusable scratch array sized at construction
or native-stream initialization.

### 4.3 `WasapiAudioRenderer`

This class owns one platform thread per negotiated Session and no Netty,
Channel, JavaFX, or application-global state. It depends on:

- `AudioPipeline`;
- a WASAPI-specific immutable config;
- an injectable `WasapiStreamFactory`;
- the shared PCM fill policy; and
- the existing Renderer failure listener.

Startup failures complete the start future exceptionally and do not also call
the runtime failure listener. The Session handshake path consumes that failure
once and maps it to `SERVER_ERROR`. Failures after successful start invoke the
failure listener once; `SessionManager` posts them to the owning Channel
EventLoop and performs existing idempotent Session/Channel cleanup.

### 4.4 Native stream boundary

`WasapiStreamFactory.open(...)` and `WasapiStream` form the fakeable boundary
between Renderer policy and JNA. Opening and every audio/COM operation happen
on the Renderer thread. `WasapiStream` exposes only lifecycle and frame-based
operations needed by the Renderer:

- immutable stream information;
- prime silence;
- start;
- wait for render or stop event;
- query writable frames;
- write/release a caller-owned PCM region or native silence;
- stop; and
- close.

Only the stop-event signal is cross-thread. The real implementation protects
publication/removal of its native stop handle with a short monitor so `stop()`
cannot signal a handle after it is closed. The signal operation is bounded and
does not access an audio device.

### 4.5 JNA bindings

Bindings live under `io.audiobridge.desktop.audio.wasapi` rather than a Java
package segment named `native`. Package-private COM wrappers extend JNA
Platform's `Unknown` support and contain explicit, reviewed vtable indices for:

- `IMMDeviceEnumerator`;
- `IMMDevice`;
- `IAudioClient3` including inherited `IAudioClient`/`IAudioClient2` methods;
  and
- `IAudioRenderClient`.

JNA Platform supplies core Win32 types, Ole32/COM helpers, Kernel32 events, and
HRESULT support. The project supplies only Core Audio interfaces and constants
that JNA Platform does not already define. `WAVEFORMATEX` layout and all GUIDs,
vtable indices, flag values, HRESULT handling, and ownership rules receive
focused tests.

The implemented render path resolves hot COM and Kernel32 functions once,
retains complete fixed argument arrays, passes raw by-reference storage
pointers, reuses one returned-pointer view, and preboxes every legal endpoint
frame argument during stream open. This removes project-created per-event call
objects. JNA 5.19.1's supported public `Function.invokeInt` still clones each
argument array internally; that residual is explicitly measured rather than
described as zero allocation. The eager frame cache is capped at 48000 frames
(one second); a larger endpoint buffer is a visible startup error.

## 5. Asynchronous handshake integration

The M7 response contract remains byte-for-byte unchanged. M8 changes only the
time at which an accepted response becomes available.

```text
HANDSHAKE decoded on EventLoop
    -> AudioSession validates state and 48000/2/16
    -> CONNECTED -> NEGOTIATING
    -> Pipeline starts
    -> Renderer.start() launches native thread
    -> handler observes start future without blocking
    -> completion is always re-dispatched onto the Channel EventLoop
       -> success and still-current Session: NEGOTIATING -> READY,
          write ACCEPTED, keep Channel open
       -> startup failure and still-current Session: FAILED,
          stop components, write SERVER_ERROR, close after write
       -> Session/Channel already closed or failed: ignore stale completion
```

Immediate semantic rejections remain immediate:

- unsupported format -> `UNSUPPORTED_AUDIO_FORMAT`;
- duplicate handshake, including while `NEGOTIATING` -> `INVALID_STATE`.

AUDIO remains illegal until the Session is `READY`. The pending startup attempt
is identified by its request sequence so a stale completion cannot accept a
different or already failed handshake. Session state transitions remain
centralized and completion transitions execute on the owning EventLoop.

`SessionRouteResult.noResponse()` remains the singleton result for AUDIO,
HEARTBEAT, and CONTROL. The asynchronous handshake-only result may allocate;
the AUDIO hot path does not.

## 6. Native lifecycle and call order

The real stream uses this strict Renderer-thread sequence:

1. `CoInitializeEx(NULL, COINIT_MULTITHREADED)`.
2. Create manual stop and auto-reset render event handles.
3. `CoCreateInstance(MMDeviceEnumerator)`.
4. `GetDefaultAudioEndpoint(eRender, eMultimedia)`.
5. `IMMDevice::Activate(IID_IAudioClient3)`.
6. Build and validate fixed PCM `WAVEFORMATEX`.
7. Query `GetSharedModeEnginePeriod` and select the reported default period.
8. `InitializeSharedAudioStream(AUDCLNT_STREAMFLAGS_EVENTCALLBACK, ...)`.
9. `SetEventHandle(renderEvent)`.
10. `GetBufferSize` and `GetService(IID_IAudioRenderClient)`.
11. Prime the complete endpoint buffer with native silence.
12. Join MMCSS task `Audio` on the same Renderer thread.
13. Call `IAudioClient::Start` and complete the start future.
14. Wait with `WaitForMultipleObjects(renderEvent, stopEvent, FALSE, INFINITE)`.
15. On a render event, compute `availableFrames = bufferFrames - paddingFrames`.
16. For nonzero availability, alternate `GetBuffer` and `ReleaseBuffer` on the
    same thread. Use `AUDCLNT_BUFFERFLAGS_SILENT` when the whole region is
    silence; otherwise copy the reusable Java scratch buffer to native memory.
17. On stop or failure, call `IAudioClient::Stop` if started.
18. Revert MMCSS, release `IAudioRenderClient`, `IAudioClient3`, `IMMDevice`,
    and `IMMDeviceEnumerator` in reverse acquisition order, close both event
    handles, and call `CoUninitialize` only after successful COM initialization.

Partial initialization failures follow the same reverse cleanup. Every
nonzero-frame `GetBuffer` must have exactly one `ReleaseBuffer`, and both calls
must occur on the Renderer thread. These requirements follow Microsoft's
WASAPI rendering contract:

- https://learn.microsoft.com/en-us/windows/win32/coreaudio/rendering-a-stream
- https://learn.microsoft.com/en-us/windows/win32/api/audioclient/nf-audioclient-iaudiorenderclient-getbuffer
- https://learn.microsoft.com/en-us/windows/win32/api/audioclient/nn-audioclient-iaudioclient3

## 7. Format, period, and latency policy

The only stream format is:

| Field | Value |
|---|---:|
| `wFormatTag` | `WAVE_FORMAT_PCM (1)` |
| `nChannels` | `2` |
| `nSamplesPerSec` | `48000` |
| `wBitsPerSample` | `16` |
| `nBlockAlign` | `4` |
| `nAvgBytesPerSec` | `192000` |
| `cbSize` | `0` |

There is no application resampler or format converter in M8. If the shared
engine rejects the format, the handshake returns `SERVER_ERROR`; the Wire
contract is not silently changed.

M8 requests the engine's reported default shared-mode period, not its minimum
period. This prioritizes stable first playback and broad device compatibility.
The actual period and endpoint buffer frames are recorded. A later measured
latency task may request a shorter supported period using the
minimum/fundamental/maximum values returned by `IAudioClient3`.

The existing 60 ms network prebuffer remains unchanged in M8. Therefore M8
does not claim the final sub-50 ms end-to-end target. Buffer tuning is deferred
until real Android-to-Windows measurements exist.

## 8. Stop, failure, and race semantics

- `start()` and `stop()` are idempotent and return shared futures.
- `stop()` never waits; it publishes a flag and signals the native stop event
  when available.
- Stop before/during native initialization prevents `ACCEPTED`, unwinds any
  acquired resources, and completes termination.
- Channel inactivity while negotiating removes the Session and makes later
  native-start completion stale; no response is written to the closed Channel.
- Startup native failure maps exactly once to handshake `SERVER_ERROR`.
- Runtime `AUDCLNT_E_DEVICE_INVALIDATED`, resource invalidation, wait failure,
  GetBuffer/ReleaseBuffer failure, or unexpected native/JNA error marks the
  Renderer failed, reports one failure to SessionManager, closes the Channel,
  and releases all resources.
- Cleanup attempts every remaining release even after an earlier cleanup
  error. Later errors are suppressed onto the primary failure.
- Normal stop reaches `STOPPED`; unexpected native failure remains `FAILED`.
- No EventLoop waits for device startup, events, termination, or native cleanup.

## 9. Metrics

Common Renderer metrics continue to report state, thread liveness, cycles,
requested/read/silence bytes, underflow/rebuffer, Pipeline occupancy,
timestamps, and failure reason. The immutable snapshot gains:

- backend (`SIMULATED` or `WASAPI`);
- engine period frames; and
- endpoint buffer frames.

For WASAPI, one render cycle is one nonzero writable-buffer service pass.
Deadline-miss fields remain zero because the engine event, not a Java deadline,
drives the Renderer. Metrics creation may allocate. After warmup, the
project-controlled service path creates no per-cycle PCM array, call container,
pointer view, log entry, or formatted message. The supported public JNA layer
has a measured 120-byte Java-heap residual per complete event: 88 bytes for the
three COM calls and 32 bytes for the cached Windows wait. On Java 21.0.11/JNA
5.19.1, the 40,000-cycle fake-COM test measured 552 bytes/cycle for production,
552 for the matched public-JNA baseline, and 432 for the raw bridge baseline,
for a 0-byte/cycle project delta. This is not a zero-allocation claim for JNA,
native heap work, failure paths, or a real audio device.

## 10. Production composition

`ApplicationContext` explicitly constructs the production WASAPI Renderer
factory and injects it into `SessionManager`. Tests inject simulated or
controllable factories and never open a real device accidentally. This keeps
native selection at the application composition root rather than hiding it in
network code or making unit tests environment-dependent.

The headless application remains the only entry point. Starting the TCP server
does not open an audio endpoint. A native stream is opened only for a legal
handshake, and `ACCEPTED` waits for that stream to become ready.

## 11. Test strategy

### Normal device-independent tests

- Shared filler: variable frame counts, prebuffer, full/partial silence,
  underflow/rebuffer, alignment, metrics, repeated cycles, and array reuse.
- Simulated Renderer regression after extraction.
- WASAPI Renderer with a strict fake stream: initialization success/failure,
  initial silence, event writes, variable availability, zero availability,
  stop before/during/after start, idempotence, wait failure, device
  invalidation, cleanup order, single failure notification, and no leaked
  thread.
- Session/handler: pending handshake remains `NEGOTIATING`; success responds
  `ACCEPTED`; native startup failure responds `SERVER_ERROR`; duplicate/AUDIO
  during negotiation fail; channel close makes completion stale; callbacks
  return to the EventLoop; no hot-path allocation regression.
- JNA binding constants and structure layout, GUIDs, vtable slots, HRESULT
  translation, frame/byte arithmetic, and a warmed renderer-thread allocation
  regression with matched public/raw JNA baselines.
- Application composition test proves production selects WASAPI while tests
  can inject a fake factory.

All normal Gradle tests must pass without an audio endpoint and without
producing sound.

### Opt-in Windows native tests

A separate Gradle task, excluded from normal `test`, runs only on Windows with
an available default render endpoint. It:

- opens 48000/2/16 in shared event-driven mode;
- primes and starts the stream;
- renders bounded silence and a bounded deterministic low-amplitude tone;
- stops within a timeout;
- verifies COM/interface/handle cleanup and no surviving Renderer thread; and
- prints actual engine period and endpoint-buffer frames for the test report.

Listening quality, device switching, multi-hour playback, and final latency
remain manual/future validation and must not be claimed by unit tests.

## 12. Build and documentation

`desktop-app` adds `net.java.dev.jna:jna-platform:5.19.1`, which brings the
matching core JNA dependency. Normal distribution tasks must include the JNA
JARs. No JavaFX dependency is added.

The implementation synchronizes at least:

- `README.md`;
- `docs/00-project/01-CurrentStatus.md`;
- `docs/02-architecture/03-ThreadModel.md`;
- `docs/02-architecture/05-AudioPipeline.md`;
- `docs/02-architecture/06-StateMachine.md`;
- `docs/04-desktop/01-DesktopArchitecture.md`;
- `docs/04-desktop/02-DesktopModuleDesign.md`;
- `docs/04-desktop/03-DesktopClassDesign.md`;
- `docs/04-desktop/04-DesktopStartupSequence.md`; and
- a focused WASAPI implementation/lifecycle document.

Target documents must distinguish implemented behavior from future device
selection, hot switching, and exclusive mode.

## 13. Acceptance criteria

- Windows 10+ is the documented Desktop minimum.
- Production Sessions use `WasapiAudioRenderer`; normal tests remain fully
  device-independent.
- A handshake does not receive `ACCEPTED` until the native stream is running.
- Default-device or format initialization failure returns `SERVER_ERROR` and
  closes only after that response write completes.
- Runtime native failure fails the Session and closes the Channel.
- COM, interfaces, MMCSS registration, and Kernel handles are acquired and
  released on the correct threads and in safe order.
- Every native buffer acquisition has a same-thread release.
- Render-event processing is non-blocking with respect to PCM availability,
  uses no per-cycle temporary PCM array, and preserves frame alignment.
- EventLoop code never waits, joins, or accesses a WASAPI device.
- `clean build`, protocol tests, Desktop tests, and `git diff --check` pass.
- The opt-in Windows native task passes on the development machine's default
  render endpoint, or reports a precise environmental blocker without
  weakening normal tests.

## 14. Known risks

- COM vtable bindings are ABI-sensitive and require precise tests plus native
  smoke validation.
- Real devices may reject the fixed format even in shared mode; M8 intentionally
  fails rather than adding an unmeasured resampler.
- Shared-mode default period plus the current 60 ms prebuffer cannot yet prove
  the project-wide latency target.
- Device removal intentionally drops the connection; automatic recovery is a
  later Session/reconnect design.
- JNA native loading behavior on future JDK releases may require native-access
  JVM flags; Java 21 is the supported runtime for M8.
- The measured 120-byte/event public-JNA residual is specific to JNA 5.19.1's
  `Function.invokeInt` argument-array cloning. A JNA upgrade must rerun the
  allocation regression; eliminating it would require an unsupported internal
  API or a maintained native shim.
