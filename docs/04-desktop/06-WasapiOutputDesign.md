# AudioBridge WASAPI Output Design

> Status: implemented for the headless Windows receiver
> Platform: Windows 10+
> Native bridge: JNA/JNA Platform 5.19.1
> Last updated: 2026-07-29

## 1. Scope and invariants

Production Desktop playback uses a dedicated `WasapiAudioRenderer` and
`JnaWasapiStream`. It supports exactly:

- default Windows render endpoint (`eRender`, role `eMultimedia`);
- shared mode through `IAudioClient3`;
- event-driven rendering with `AUDCLNT_STREAMFLAGS_EVENTCALLBACK`;
- the endpoint's default shared engine period;
- PCM 48000 Hz, stereo, signed 16-bit little-endian (`WAVEFORMATEX`, four bytes
  per frame).

The implementation deliberately has no device picker, default-device hot
switch, retry/fallback, exclusive mode, resampler, or automatic format
conversion. Endpoint incompatibility is a visible startup error.

## 2. Composition and lazy endpoint open

Public `ApplicationContext` constructors inject a
`WasapiAudioRendererFactory` backed by `JnaWasapiStreamFactory`. Ordinary tests
inject fake, controllable, or simulated factories. A low-level no-argument
`SessionManager` uses `SimulatedAudioRenderer` with `DiscardingPcmOutput`; this
is not the public production composition.

Starting the headless TCP server creates no native resources. Channel activation
creates a renderer object but does not start its thread. Only a valid first
48000/2/16 handshake starts `audiobridge-wasapi-<sessionId>` and opens the
endpoint on that thread. Unsupported, duplicate, malformed, or unknown-version
handshakes do not create a usable native stream.

## 3. Native binding boundary

Small JNA wrappers bind only the COM vtable slots used by this implementation:

- `IMMDeviceEnumerator.GetDefaultAudioEndpoint`;
- `IMMDevice.Activate(IAudioClient3)`;
- `IAudioClient3.GetSharedModeEnginePeriod`;
- `IAudioClient3.InitializeSharedAudioStream`;
- `IAudioClient.GetBufferSize`, `GetCurrentPadding`, `SetEventHandle`, `Start`,
  `Stop`, and `GetService`;
- `IAudioRenderClient.GetBuffer` and `ReleaseBuffer`.

COM calls use the Windows calling convention. Native HRESULTs are preserved in
`WasapiException` with operation name and hexadecimal code. Contract tests
cover GUIDs, vtable slots/calling convention, `WAVEFORMATEX`, HRESULT handling,
and fixed-format validation without opening a device.

## 4. Renderer thread ownership

All stream operations other than `signalStop()` are confined to the thread that
called `WasapiStreamFactory.open`. `ComApartment`, `JnaWasapiStream`, and MMCSS
cleanup assert owner-thread use.

Acquisition order:

```text
COM apartment
  -> render event
  -> stop event
  -> MMDevice enumerator
  -> default endpoint
  -> IAudioClient3
  -> IAudioRenderClient
  -> MMCSS Audio registration
```

After the endpoint buffer size is known, `JnaWasapiStreamFactory` first
allocates one endpoint-buffer-sized array and passes it to `JnaWasapiStream`.
The stream retains and length-validates that array; the current hot render path
does not use it. After `open()` returns, `WasapiAudioRenderer` allocates a
second endpoint-buffer-sized fill array for `PcmBufferFiller` and
`stream.write`. Both arrays are fixed for their stream/renderer lifetime, so
normal render events do not allocate PCM arrays. The stop event is manual-reset
so a stop signal cannot be consumed/lost by one wait cycle. A monitor prevents
cross-thread signalling from racing a stream after it has been unpublished for
close.

Cleanup first stops a started audio client, then releases the stack in reverse:

```text
MMCSS revert
  -> IAudioRenderClient.Release
  -> IAudioClient3.Release
  -> endpoint.Release
  -> enumerator.Release
  -> close stop event
  -> close render event
  -> CoUninitialize
```

Partial startup follows the same reverse stack. Cleanup failures are preserved
as the primary or suppressed failures rather than hiding the original error.

## 5. Initialization and readiness

`JnaWasapiStreamFactory.open` validates `PcmAudioFormat.DESKTOP_PCM`, creates
the native ownership stack, queries the endpoint default engine period, and
calls:

```text
InitializeSharedAudioStream(
    AUDCLNT_STREAMFLAGS_EVENTCALLBACK,
    defaultPeriodFrames,
    PCM_48000_2_S16LE,
    nullSessionGuid
)
```

It assigns the render event, reads the endpoint buffer size, acquires the render
client, primes the entire endpoint buffer with the WASAPI silent flag, and
registers MMCSS task `Audio`. The renderer then publishes the stream, performs
an idempotent prime, and calls native `Start`.

Successful native `Start` is the readiness linearization point. Only then does
the readiness future complete and only the Channel EventLoop continuation may
transition `NEGOTIATING -> READY` and send `ACCEPTED`.

Open/prime/start failure completes readiness exceptionally. The Session sends
`SERVER_ERROR` and closes after that response. Stop racing before committed
startup remains cancellation and cannot be converted into a false success.

## 6. Event-driven PCM transfer

The renderer waits indefinitely on the render event and stop event, never on
network data. For each render event:

1. `GetCurrentPadding` obtains queued endpoint frames;
2. writable frames are `bufferFrames - paddingFrames` and must remain within
   the endpoint buffer;
3. `PcmBufferFiller` prepares exactly that byte count in the reusable scratch;
4. until the 2880-frame/60 ms prebuffer threshold is reached, it leaves queued
   PCM untouched and prepares silence;
5. in running state it reads non-blockingly from the bounded Pipeline,
   zero-fills a short suffix, and returns to prebuffering after underflow;
6. `GetBuffer`/`ReleaseBuffer` are always paired; non-silent bytes are copied
   directly to the native pointer, while a wholly silent range uses
   `AUDCLNT_BUFFERFLAGS_SILENT`.

Normal render events reuse the renderer fill array and JNA by-reference
holders. The code does not allocate a new PCM array, log per event, invoke
network code, wait for PCM, or call a device from the EventLoop.

## 7. Runtime failure and stop

After readiness succeeds, wait/padding/write/stop/cleanup failure marks renderer
metrics `FAILED` and invokes the failure listener. `SessionManager` hands this
callback to the owning Channel EventLoop, transitions the accepted Session to
`FAILED`, removes it, and closes the Channel.

`stop()` is idempotent and non-blocking. It records the request and signals the
published stop event. The renderer thread performs native stop and close, then
completes its shared termination future. The application/server boundary may
await termination; EventLoop paths never join it.

## 8. Buffer and latency posture

The Pipeline RingBuffer is fixed at 4800 frames/100 ms. Stable production
prebuffer is 2880 frames/60 ms. The native engine period and endpoint buffer are
device-reported and may vary. Because prebuffer alone exceeds 50 ms, the project
does not currently claim sub-50 ms end-to-end latency.

Android-to-Windows measurement, endpoint period/buffer capture across devices,
glitch/underflow listening checks, and tuning must follow Android
capture/transport implementation.

## 9. Test boundary and current evidence

Ordinary tests use fake streams to validate async readiness, exact PCM and
silence content, startup/runtime failure, stop races, call order, reverse
cleanup, EventLoop handoff, and named-thread exit. The deterministic exact-tone
verifier has four device-independent contract cases.

`wasapiIntegrationTest` is opt-in and strict. It opens the current default
endpoint for a silence lifecycle and exact precomputed tone path. It never
falls back, retries another format, enables automatic conversion, or turns an
incompatible endpoint into a skip. The latest literal native result, including
any endpoint period/buffer or blocking HRESULT, is recorded in
`docs/00-project/01-CurrentStatus.md`.

These tests support cleanup of the resources owned by this implementation; they
do not prove OS-wide leak freedom, listening quality, or end-to-end latency.
