# Android Sender Architecture

> Implemented baseline: Android Sender Core
> Last audited: 2026-08-13

## Scope and platform boundary

`android-app` is an Android 10+ (`minSdk 29`) Compose application that captures
eligible playback audio after MediaProjection consent and sends it to a manually
entered Desktop TCP endpoint. It implements the first sender path, not the full
MVP: UDP Discovery, automatic reconnect, host/port persistence, heartbeat
timeout/ACK, `DISCONNECT`, device selection, and JavaFX remain absent.

The build boundary is deliberate:

| Module | Target | Responsibility |
|---|---|---|
| `common` | Java 17 | platform-neutral shared utilities |
| `protocol` | Java 17 | packet models, constants, structural `ByteBuffer` codec |
| `protocol-netty` | Java 21 | Desktop-only Netty framing adapters |
| `desktop-app` | Java 21 | Netty sessions and Windows WASAPI output |
| `android-app` | Android/JVM 17 | Compose, foreground service, capture, TCP sender |

Android depends on `protocol` (and its transitive `common` dependency), not on
`protocol-netty`, Netty, JNA, JavaFX, or Desktop code.

## User and service lifecycle

The single Compose screen contains Desktop host, port (default `28766`), Start,
Stop, state/failure text, and selected sender metrics. `SenderStatusStore` is the
only UI bridge: Activity and service publish immutable snapshots/notices, and
Compose observes its `StateFlow`.

Start first validates host and port. The Activity requests `RECORD_AUDIO` and,
on Android 13+, notification permission, then launches the system projection
consent prompt. On successful consent it passes host, port, result code, and the
one-time projection Intent directly to `AudioCaptureService`. The token is not
written to preferences, disk, or a restartable service command.

The service parser distinguishes valid START/STOP from malformed commands. Only
one successfully claimed, fully populated START enters the `mediaProjection`
foreground-service type and creates sender resources. Cold STOP, malformed
input, and duplicate START do not wrongly start a foreground capture session.
The service returns `START_NOT_STICKY`, registers `MediaProjection.Callback`
before capture starts, and treats projection revocation as a normal terminal
stop. Notification Stop and the screen Stop converge on the same coordinator.

## State and handshake gates

The service-owned state machine is:

```text
IDLE -> STARTING -> CONNECTING -> NEGOTIATING -> STREAMING
                    any active state -> STOPPING -> STOPPED
                    any active/STOPPING state -> FAILED
```

Only events mutate state. The first terminal cause wins. Final STOPPED/FAILED
publication and pool reset happen only after blocking workers have really
exited. Generic lifecycle/worker nonresponse across both bounded join windows
is recorded as a cleanup failure and becomes `FAILED` after the worker exits;
the capture-construction Stop exception below is deliberately narrower.

`TcpSenderTransport` uses a regular socket, a three-second connect timeout,
`TCP_NODELAY`, and a three-second handshake-read timeout. It writes a canonical
six-byte `HANDSHAKE` payload using sequence 1, then decodes an independent
15-byte `HANDSHAKE_RESPONSE`. It requires response correlation to request
sequence 1, canonical server format 48000/2/16, and status `ACCEPTED`. Timeout,
EOF, wrong type/correlation/format, malformed data, or any rejection is
terminal. Capture starts only after acceptance; AUDIO is never sent before it.

The transport then sends exact 20 ms AUDIO packets: 48,000 Hz, two channels,
signed 16-bit little-endian, 960 sample frames, 3,840 PCM bytes, and 3,875 Wire
bytes. Sequence starts at 2 for the first AUDIO and increments per outbound
packet. Timestamps are monotonic microseconds derived from `System.nanoTime()`;
they are not wall-clock or cross-host synchronized time.

## Capture and bounded ownership

`AudioPlaybackCaptureConfiguration` matches `USAGE_MEDIA`, `USAGE_GAME`, and
`USAGE_UNKNOWN`. `AudioRecord` requests exactly 48,000 Hz, stereo input, and PCM
16-bit with a platform-valid buffer at least four normal chunks. There is no
resampling, channel conversion, gain processing, or compression.

Short reads are accumulated while preserving complete four-byte stereo sample
frames. Only exactly 3,840 bytes are published. A partial chunk at stop is
discarded; it is never labeled as a full 20 ms AUDIO packet.

The reusable pool contains four preallocated slots. Each owns a 3,840-byte PCM
array and a 3,875-byte Wire array. Ownership is linear:

```text
FREE -> CAPTURE -> READY -> SENDER -> FREE
```

Capture polls a free slot. Under pressure it reclaims/drops the oldest READY
slot to keep newer audio; it never mutates a slot held by the sender. If all
slots are otherwise owned, the capture opportunity is counted as a contention
drop. The sender returns each slot exactly once after socket success or failure.
There is no unbounded queue.

## Execution lanes, metrics, and teardown

`SenderController` receives four caller-owned coroutine dispatchers backed by
pairwise-distinct single-thread executors:

- control: serialized state and lifecycle decisions;
- capture: capture factory/setup/read and the current combined connect/handshake call;
- sender: ready-slot polling, encoding, and blocking socket writes;
- cleanup: socket close and capture stop/release.

An active metrics publisher emits at a throttled 250 ms default cadence.
Metrics include captured/sent/dropped frames and bytes, short reads, queue high
watermark, and transport failures.

Capture construction runs off the control lane in a non-cancellable capture
setup section. This is an ownership guarantee, not a request to ignore Stop:
the independent cleanup lane can close transport immediately while a factory
is blocked, but terminal completion waits for the setup section. A late capture
is first registered under the resource lock and then stopped/closed exactly
once; a late factory throw preserves a Stop or projection-revocation decision
that already won the race. Cleanup snapshots whether that normal decision won
while capture creation was pending. Only in that phase does a factory remaining
blocked beyond both join windows avoid promotion of the generic timeout
diagnostic, preserving terminal `STOPPED`; handshake, capture-start, worker, and
other lifecycle timeout failures remain unchanged.

Terminal cleanup records one decision, closes the socket to unblock network
I/O, stops capture to unblock `AudioRecord.read`, cancels and joins workers in
bounded windows, releases capture, returns/reset slots after ownership is safe,
stops the projection, closes dispatcher executors, removes foreground state,
and stops the service. Cleanup is idempotent and later failures do not overwrite
the first terminal cause.

## Android capture limits

MediaProjection approval alone does not guarantee PCM. Android playback capture
requires Android 10+, a source app that allows capture, a capturable usage, and
the same Android user profile. Apps can opt out. DRM/secure-content, work
profiles, device policy, or source policy can deny capture or produce no
capturable audio. AudioBridge does not bypass those restrictions and does not
claim every system sound is capturable.

## Known limitations and risks

- Addressing is manual; no UDP Discovery, reconnect, retry, or background queue
  exists.
- `TcpConnected`/`NEGOTIATING` is currently published immediately before the
  monolithic `connectAndNegotiate()` call, so the TCP connect may still be in
  progress while that state is visible.
- a zero-byte `AudioRecord` read uses `Thread.yield()` before retrying and may
  busy poll if a device repeatedly returns zero.
- Desktop production output strictly requires the current default endpoint to
  accept 48 kHz stereo shared mode. Endpoint format drift can cause
  `SERVER_ERROR`; there is no conversion or fallback.
- the Desktop stable prebuffer is 60 ms and no full Android-to-Windows latency
  measurement exists, so end-to-end latency below 50 ms is not claimed.
- automated tests/builds are not evidence of real capture, audible output, or
  service teardown on a physical device. Follow the separate device checklist.
