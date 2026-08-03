# AudioBridge WASAPI Output Design

> Status: implemented for the headless Windows receiver
> Platform: Windows 10+
> Native bridge: JNA/JNA Platform 5.19.1
> Last updated: 2026-07-30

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
  -> Win32WaitSet native HANDLE array
  -> MMCSS Audio registration
```

After `open()` reports the endpoint buffer size, `WasapiAudioRenderer`
allocates the sole endpoint-buffer-sized PCM fill array for `PcmBufferFiller`
and `stream.write`. `JnaWasapiStream` retains no PCM scratch array. During open
it resolves the hot COM vtable functions, builds complete fixed argument
containers, stores raw by-reference pointers, preboxes the endpoint frame
range, creates one reusable returned-pointer view, and builds a native two-
handle wait set backed by owned native HANDLE-array memory. Endpoint buffers
above 48000 frames/one second are rejected so the eager frame cache remains
bounded. If wrapper construction fails after `Activate` or `GetService`, the
newly returned audio-client or render-client reference is explicitly released
before the failure propagates. The stop event is manual-reset so a stop signal cannot be
consumed/lost by one wait cycle. A monitor prevents cross-thread signalling
from racing a stream after it has been unpublished for close.

Cleanup first stops a started audio client, then releases the stack in reverse:

```text
MMCSS revert
  -> close Win32WaitSet native HANDLE-array memory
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

The renderer waits on the render event and stop event with a fixed one-second
native timeout, never on network data. An ordinary timeout is handled inside the
stream and immediately waits again. If `signalStop()` recorded a stop request but
`SetEvent` failed, the next timeout returns `STOP_REQUESTED`; shutdown therefore
remains bounded without moving HANDLE ownership off the renderer thread. For each
render event:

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
   `AUDCLNT_BUFFERFLAGS_SILENT`. If pointer validation or copying fails after
   `GetBuffer`, `ReleaseBuffer` also uses the silent flag so partially written or
   undefined bytes cannot be rendered; a release failure is preserved as a
   suppressed failure.

Normal render events reuse the renderer fill array, JNA by-reference storage,
native-pointer view, preboxed frame arguments, cached vtable functions, and
cached Windows wait function. The code does not allocate a new PCM array or
project-owned native call container, log per event, invoke network code, wait
for PCM, or call a device from the EventLoop.

The allocation regression test warms 20,000 cycles and measures 40,000 complete
fake-COM event service passes on the renderer thread. On Java 21.0.11 with JNA
5.19.1, production measured 552 bytes/cycle, exactly matching an equivalent
public-JNA baseline; the project-controlled delta was 0 bytes/cycle. A raw JNA
bridge baseline measured 432 bytes/cycle. The remaining supported-public-API
cost is therefore 120 bytes/cycle: 88 from the three COM
`Function.invokeInt` calls and 32 from cached `WaitForMultipleObjects`.
The wait count is captured immediately at the injected native
`Function.invokeInt` boundary; the measured 40,000 waits and all three COM call
counts must each equal the 40,000 measured service passes.
The former Kernel32 dynamic-proxy wait measured 593-659 bytes/call across the
recorded runs. This is a bounded JNA argument-array clone residual, not a claim
that the complete Java/native renderer performs zero allocation.

## 7. Runtime failure and stop

After readiness succeeds, wait/padding/write/stop/cleanup failure marks renderer
metrics `FAILED` and invokes the failure listener. `SessionManager` hands this
callback to the owning Channel EventLoop, transitions the accepted Session to
`FAILED`, removes it, and closes the Channel.

`stop()` is idempotent and non-blocking. It records the request before signalling
the published stop event. The renderer thread performs native stop and close,
then completes its shared termination future. If signalling fails, the finite
native wait observes that recorded request within at most one second. The signal
failure remains the renderer failure reason. The application/server boundary may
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

`WasapiEndpointFormatDiagnosticTest` reports the requested PCM format, current
mix format, shared-mode closest match, and requested/mix engine-period HRESULTs.
This distinguishes an invalid binding from an endpoint whose mix sample rate
changed. The diagnostic does not change the endpoint or relax the strict native
acceptance tests.

The compatibility boundary follows Microsoft's
[Device Formats](https://learn.microsoft.com/en-us/windows/win32/coreaudio/device-formats)
and
[IAudioClient::IsFormatSupported](https://learn.microsoft.com/en-us/windows/win32/api/audioclient/nf-audioclient-iaudioclient-isformatsupported)
guidance: shared-mode conversion is limited, while the endpoint mix format is
always supported.

These tests support cleanup of the resources owned by this implementation; they
do not prove OS-wide leak freedom, listening quality, or end-to-end latency.
The allocation fixture uses in-process fake COM callbacks and a real signaled
Windows event; callback-side test allocations are removed with matched
baselines. It does not measure native-heap allocation or a successful real
audio-device service pass.
