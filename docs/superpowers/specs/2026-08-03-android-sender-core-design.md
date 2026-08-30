# AudioBridge Android Sender Core Design

> Date: 2026-08-03
> Base: `develop` at `e5bd6a0`
> Target branch: `feature/android-sender-core`
> Scope: Android capture and TCP sending, plus the minimum shared-protocol module split

## Goal

Deliver the first usable Android-to-Windows sender path for AudioBridge. An Android 10+ device
must be able to capture eligible system playback audio after explicit MediaProjection consent,
connect to a manually entered Desktop address, complete the existing Wire v1 handshake, and
stream bounded-latency PCM until the user stops, permission is revoked, the service is destroyed,
or the connection fails.

This milestone intentionally does not implement UDP Discovery, automatic reconnection, a
production-quality UI, Android audio playback, JavaFX, or changes to the Windows WASAPI path.

## Success Criteria

A release-debuggable Android application provides one small Compose screen with host, port,
start, stop, and current-state/error information. On a real Android 10+ device it can:

1. request playback-capture consent;
2. start a correctly declared MediaProjection foreground service;
3. connect to an AudioBridge Desktop receiver;
4. send the canonical 48000 Hz, stereo, signed 16-bit little-endian handshake;
5. wait for a correlated `HANDSHAKE_RESPONSE(ACCEPTED)` before sending AUDIO;
6. capture and send 20 ms PCM frames without an unbounded queue; and
7. release the projection, `AudioRecord`, socket, worker jobs, and notification on every exit
   path.

The milestone is not considered end-to-end successful solely because JVM tests pass. It also
requires a documented real-device smoke test against the Desktop receiver. Playback capture is
subject to Android platform and source-application capture policy, so a source application that
forbids capture is not an AudioBridge defect.

## Existing Wire Contract

No Wire field, type value, byte order, or packet length changes in this milestone.

- The common header is 24 bytes and all header/metadata integers are big-endian.
- PCM samples are signed 16-bit little-endian.
- `HANDSHAKE (0x02)` remains a six-byte Android-to-Desktop request:
  `sampleRate:i32 | channels:u8 | bitDepth:u8`.
- `HANDSHAKE_RESPONSE (0x07)` remains a 15-byte Desktop-to-Android response. Android requires
  `requestSequence` to equal the sent handshake sequence and requires the returned server format
  to be 48000/2/16.
- `AUDIO (0x03)` remains:
  `sampleRate:i32 | channels:u8 | frameDuration:i16 | pcmLength:i32 | pcmData`.
- `frameDuration` is interpreted as milliseconds. This sender emits `20`, giving 960 sample
  frames and 3840 PCM bytes per normal packet. The complete Wire frame is 3875 bytes.
- Sequence numbers are sender-owned unsigned bit patterns stored in Java/Kotlin `long`. The
  Android sender starts at 1 for the handshake and increments once per later outbound packet.
- Timestamps are monotonic microseconds derived from `System.nanoTime()`. They are not wall-clock
  time and are not compared between hosts.

Android sends no AUDIO before `ACCEPTED`. It fails locally on a rejection, an unknown response,
a mismatched correlation sequence, a mismatched accepted format, EOF, malformed response, or a
bounded handshake timeout. Reserved `DISCOVERY` and `DISCONNECT`, heartbeat acknowledgement, and
general request/response semantics remain future Protocol v1 work.

## Module and Build Design

### Shared protocol boundary

The current `protocol` module mixes platform-neutral packet models with Netty-specific codecs.
Android must not depend on `netty-all`. The implementation therefore uses the following module
boundary:

- `common`: platform-neutral shared utilities, compiled to Java 17-compatible bytecode;
- `protocol`: packet models, Wire constants, validation, and a platform-neutral `ByteBuffer`
  frame codec, compiled to Java 17-compatible bytecode;
- `protocol-netty`: the existing Netty Encoder/Decoder adapters and their Netty-specific tests;
- `desktop-app`: Java 21 Desktop code depending on `protocol` and `protocol-netty`;
- `android-app`: Android application depending only on `common` and `protocol` from the shared
  JVM modules.

The Netty adapters delegate complete payload serialization and validation to the neutral codec.
They remain responsible only for translating Netty buffer indices/exceptions and preserving TCP
half-packet/sticky-packet behavior. The Android sender uses the same neutral codec through fixed
or reusable `ByteBuffer` instances. This keeps one authoritative Wire implementation without
shipping Netty in the APK.

The codec must consume no bytes for an incomplete frame, consume exactly one complete frame when
available, reject invalid Magic/version/type/length before unsafe allocation, and support repeated
decode calls for sticky packets. Netty and pure-codec tests use the existing literal handshake
golden vectors, and new AUDIO vectors prevent adapter drift.

The shared modules use Java 17-compatible class files because that is the Android JVM boundary;
Desktop remains Java 21. The root Gradle convention must not blindly apply `java-library` to the
Android application module. The Android build uses an Android Gradle Plugin version compatible
with the existing Gradle 8.14 wrapper, Kotlin with its matching Compose compiler plugin,
`compileSdk 36`, `targetSdk 36`, and `minSdk 29`.

### Android application boundary

`android-app` is a real Gradle Android application module. Its production code is divided into:

- `ui`: the minimal Compose screen and a small state holder;
- `service`: foreground-service lifecycle and ownership;
- `capture`: `AudioPlaybackCaptureConfiguration` and `AudioRecord` adapter;
- `network`: TCP connection, handshake, and framed packet sending;
- `session`: explicit sender state machine and orchestration;
- `buffer`: bounded reusable PCM-frame handoff.

Android framework objects are hidden behind narrow interfaces where useful so state, transport,
queue, and cleanup behavior can be tested on the local JVM. The shared `protocol` module must not
depend on Android classes.

## User and Service Flow

### Compose screen

The screen contains:

- Desktop IPv4/hostname text input;
- port input defaulting to `28766`;
- Start button;
- Stop button; and
- human-readable state and last failure.

Input is validated before requesting projection consent. The UI does not persist the
MediaProjection result token. Host/port persistence is optional for this milestone and must not
delay the core path.

### Permission and foreground service

Start launches the system screen-capture consent activity. If consent is denied or canceled, the
state returns to idle with a nonfatal explanation. If consent is granted, the Activity passes the
one-time result code/data directly to `startForegroundService`.

The service:

1. enters foreground immediately with an ongoing notification and a Stop action;
2. declares the `mediaProjection` foreground-service type and required permissions;
3. obtains the `MediaProjection` only after foreground startup;
4. registers `MediaProjection.Callback` before starting capture;
5. returns `START_NOT_STICKY`, because a projection token cannot be silently reused; and
6. owns all capture, network, and session resources until terminal cleanup.

On Android versions that expose notification permission, the UI requests it and explains a
denial, but notification permission state is not treated as MediaProjection consent. The service
still obeys the platform foreground-service notification requirements and declares both the base
foreground-service permission and the media-projection-specific foreground-service permission.

Projection revocation is a normal terminal event: it stops streaming, closes the transport,
releases capture, and updates the visible state. A repeated stop, callback, destruction, or error
must be safe and must not start a second cleanup sequence.

## Sender State Machine

The service-owned state machine is event-driven; callers cannot assign states directly.

| State | Meaning |
|---|---|
| `IDLE` | No permission token or active service resources |
| `STARTING` | Foreground service and projection/capture resources are being created |
| `CONNECTING` | TCP connect is in progress |
| `NEGOTIATING` | Handshake sent; awaiting the correlated response |
| `STREAMING` | Handshake accepted and AUDIO may be sent |
| `STOPPING` | Idempotent cleanup has begun |
| `STOPPED` | User/revocation/lifecycle cleanup completed normally |
| `FAILED` | A terminal failure was recorded and cleanup completed or is completing |

Representative events are `START_REQUESTED`, `SERVICE_STARTED`, `TCP_CONNECTED`,
`HANDSHAKE_ACCEPTED`, `STOP_REQUESTED`, `PROJECTION_REVOKED`, `REMOTE_CLOSED`,
`PROTOCOL_ERROR`, `CAPTURE_ERROR`, and `TRANSPORT_ERROR`.

Only `NEGOTIATING -> STREAMING` enables AUDIO. A response received in any other state, a second
start for the same service instance, or an impossible transition is rejected explicitly. The
first terminal cause is retained for UI/diagnostics; later cleanup failures may be attached but
must not replace it.

## Capture Format and Source Policy

Production capture uses:

- `AudioPlaybackCaptureConfiguration` associated with the approved projection;
- capturable usages `USAGE_MEDIA`, `USAGE_GAME`, and `USAGE_UNKNOWN`;
- `AudioFormat.ENCODING_PCM_16BIT`;
- sample rate 48000;
- stereo channel input mask; and
- `AudioRecord` buffer capacity at least the platform minimum and large enough for several 20 ms
  frames.

Playback capture is limited to audio from the same Android user profile and to source
applications/usages that Android permits to be captured. These platform restrictions are surfaced
as capability or no-capturable-audio diagnostics; the sender does not attempt to bypass them.

The application declares `RECORD_AUDIO`. Capture construction and `AudioRecord.startRecording()`
must both be checked. Android may return fewer than 3840 bytes from a read. The capture adapter
accumulates only complete four-byte PCM sample frames and emits a normal Wire packet only after a
complete 3840-byte/20 ms chunk is ready. A final partial chunk is discarded during stop; it is
never sent with a false 20 ms duration.

No resampling, channel conversion, gain processing, or compression is performed. A device that
cannot create the exact format fails clearly rather than silently negotiating a different Wire
format.

## Bounded PCM Handoff

Capture and network writes run on separate owned workers so a slow socket does not block
`AudioRecord.read`. They communicate through a fixed-capacity single-producer/single-consumer pool
of reusable frame slots.

- Each slot owns storage for exactly 3840 PCM bytes and is allocated during service startup.
- The ready queue and free queue have fixed capacity; no unbounded Kotlin `Channel` is used.
- The capture worker takes a free slot without waiting, fills it, and offers it to the ready queue.
- If no free slot exists, it reclaims/drops the oldest ready slot when possible, records a dropped
  frame, and keeps the newest audio. It never overwrites a slot owned by the network worker.
- The network worker may block on socket I/O but not while holding any capture-side lock. After a
  write succeeds or fails it returns ownership of the slot exactly once.
- Stop closes the socket to unblock I/O, stops `AudioRecord` to unblock capture, joins workers with
  bounded waits off the main thread, and then clears both queues.

The initial capacity is four frames (80 ms of queued PCM). It is a conservative correctness-first
limit, not a latency promise. Metrics include captured frames/bytes, sent frames/bytes, queue high
watermark, capture-side drops, short reads, and transport failures. Later real-device profiling
may tune the capacity but must not make it unbounded.

## TCP and Handshake Behavior

TCP work runs off the main thread and outside Android lifecycle callbacks. The production
transport uses a regular `Socket` with:

- a bounded three-second connect timeout;
- `TCP_NODELAY` enabled;
- a bounded three-second handshake read timeout; and
- close as the universal unblock mechanism during stop.

After connection, the sender writes one canonical handshake and decodes exactly one response.
The response must be structurally valid, type `HANDSHAKE_RESPONSE`, correlated to the request,
and canonical. Status handling is:

- `ACCEPTED`: enter `STREAMING`;
- `UNSUPPORTED_AUDIO_FORMAT`: fail with the Desktop-supported format;
- `INVALID_STATE`: fail as a session/protocol rejection;
- `SERVER_ERROR`: fail as a Desktop renderer/startup failure.

The sender never treats timeout or EOF as acceptance. Once streaming, each ready PCM slot becomes
one AUDIO frame with the next sequence, monotonic timestamp, sample rate 48000, channels 2,
`frameDuration=20`, and `pcmLength=3840`. A socket write error is terminal. The first milestone
does not reconnect and does not buffer audio for a future connection.

CONTROL and HEARTBEAT are not emitted by the Android sender in this milestone. Normal continuous
AUDIO already updates Desktop session activity, and heartbeat timeout semantics are not frozen.

## Allocation and Threading Rules

- Compose and Activity callbacks never perform capture, connect, read, encode, or socket write.
- Android framework capture calls run only on the capture worker.
- TCP connect/read/write and protocol framing run only on transport workers.
- No network worker calls Android UI APIs directly; it publishes immutable state snapshots.
- Steady-state capture and send reuse the fixed PCM slots and framing buffers. Packet cadence must
  not allocate a new PCM `ByteArray` per 20 ms frame.
- Logging on the hot path is sampled or limited to state changes/errors.
- Cleanup is idempotent and has one owner. Worker cancellation alone is insufficient: the service
  explicitly closes the socket and stops/releases `AudioRecord` and `MediaProjection`.

Coroutines provide lifecycle ownership and structured cancellation, while blocking platform calls
remain confined to dedicated IO workers. No worker uses the Netty EventLoop or Desktop renderer
threads.

## Error Handling and User Feedback

Errors are classified into permission, capture capability, connection, handshake rejection,
protocol, projection revocation, and unexpected internal failures. UI text is concise, while logs
retain the exception and relevant state/metric snapshot without dumping PCM or projection data.

Any failure after service startup follows the same terminal sequence:

1. atomically record the first failure;
2. transition to `FAILED` through the state machine;
3. request idempotent cleanup;
4. unblock capture and network operations;
5. release resources in reverse ownership order; and
6. stop foreground state and the service.

No failure path retries, silently changes audio format, or continues sending after an uncertain
handshake state.

## Test Strategy

Implementation follows visible RED/GREEN tests.

### Shared protocol

- Pure codec round trips for every implemented packet type.
- Existing handshake literal golden vectors encode and decode identically.
- New literal 20 ms AUDIO vector verifies all offsets, mixed byte order, and 3875-byte length.
- Half packet, byte-by-byte fragmentation, multiple sticky packets, and trailing partial packet.
- Invalid Magic/version/type, negative/oversized payload, invalid fixed lengths, invalid response
  status, AUDIO length mismatch, and destination-capacity failure.
- Netty adapters produce/consume the same bytes as the neutral codec without changing current
  Desktop framing behavior.

### Android local JVM tests

- Sender state transitions and every illegal transition.
- No AUDIO before correlated `ACCEPTED`.
- All handshake rejection statuses, timeout, EOF, malformed response, and wrong correlation.
- Sequence/timestamp progression and exact 20 ms frame metadata.
- Queue ownership, wrap/reuse, overflow drops-oldest policy, and no torn/reused-in-flight frame.
- Short `AudioRecord`-style reads aggregate correctly; partial sample frames/final chunks are not
  emitted.
- User stop, projection revocation, capture failure, transport failure, repeated stop, and service
  destruction each release fake resources exactly once.
- A concurrency stress test processes at least 100000 patterned frames with a timeout and verifies
  that all delivered frames are complete; explicitly recorded drops are allowed.

### Android build and device validation

- `:android-app:testDebugUnitTest` passes.
- `:android-app:assembleDebug` succeeds with the installed command-line SDK.
- Existing protocol/Desktop tests remain green after the module split.
- Lint is run for the Android module and all actionable errors are resolved.
- On a real Android 10+ device: install debug APK, connect by manual IP, approve projection, play a
  capturable media source, observe Desktop `ACCEPTED`/STREAMING and audible WASAPI output, then
  stop and verify the service notification and named workers disappear.
- Repeat device validation for denial, Desktop unavailable, Desktop rejection, cable/network loss,
  and projection revocation where practical.

If no physical device is connected during implementation, automated build/test completion is
reported separately from pending end-to-end acceptance; it is never described as a successful
real audio bridge.

## Documentation Changes

Implementation updates:

- `docs/00-project/01-CurrentStatus.md`;
- the relevant files under `docs/02-architecture` and `docs/03-protocol`;
- a new Android architecture/usage document under `docs/04-android`;
- Gradle/module documentation where module names are listed; and
- real-device verification instructions and observed results.

The docs must state that Protocol v1 remains draft, manual addressing is temporary, only
48000/2/16 is supported, Android source applications can opt out of capture, and the current
Desktop endpoint must itself be configured for the strict 48 kHz shared-mode path.

## Validation Commands

Run on Windows PowerShell from the repository root:

```powershell
.\gradlew.bat clean build --rerun-tasks
.\gradlew.bat :protocol:test --rerun-tasks
.\gradlew.bat :protocol-netty:test --rerun-tasks
.\gradlew.bat :desktop-app:test --rerun-tasks
.\gradlew.bat :android-app:testDebugUnitTest --rerun-tasks
.\gradlew.bat :android-app:assembleDebug --rerun-tasks
.\gradlew.bat :android-app:lintDebug --rerun-tasks
git diff --check
```

Native WASAPI integration remains environment-dependent and is reported separately. A strict
48 kHz-incompatible Windows default endpoint may reject the handshake with `SERVER_ERROR`; that
does not permit Android to send AUDIO anyway.

## Non-Goals

- UDP Discovery;
- automatic reconnection or background retry;
- DISCONNECT, heartbeat acknowledgement, or protocol-version negotiation redesign;
- resampling, channel conversion, compression, encryption, or Internet transport;
- polished navigation, device lists, settings, analytics, or persistence;
- JavaFX or changes to JNA/WASAPI behavior;
- supporting capture below Android 10; and
- bypassing an application's or Android's playback-capture policy.

## Acceptance Criteria

- Android compiles as a real application module with `minSdk 29` and does not package Netty.
- One shared platform-neutral codec defines the existing Wire bytes used by Android and Desktop.
- Existing Wire golden vectors and Desktop behavior remain byte-for-byte compatible.
- Android waits for a valid correlated `ACCEPTED` before AUDIO.
- Normal AUDIO packets contain exactly 3840 bytes of aligned PCM and advertise 20 ms.
- Capture-to-network buffering is fixed, reusable, drops oldest under pressure, and cannot grow
  without bound.
- Foreground service, projection, capture, socket, and workers are released idempotently on every
  tested exit path.
- Full JVM/Android builds and tests pass, with fresh counts reported.
- Real-device status is stated honestly: either the smoke test passes with recorded evidence or it
  remains an explicit acceptance blocker.
- No UDP Discovery, reconnect, protocol field change, Desktop native-output redesign, automatic
  commit/push, or merge is included in the implementation phase unless separately authorized.
