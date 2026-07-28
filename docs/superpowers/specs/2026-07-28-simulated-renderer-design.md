# M6 Simulated Renderer and Buffer Benchmark Design

> Status: approved for implementation
> Branch: `feature/simulated-renderer`
> Date: 2026-07-28
> Wire impact: none

## 1. Goal

M6 validates that the implemented Desktop receive pipeline can consume fixed
PCM at real sampling cadence for an extended period without an unbounded
buffer, deadlock, torn sample frames, lifecycle leaks, or continuing latency
growth. It adds a simulated output path but no native audio device access.

The fixed format remains:

| Property | Value |
|---|---:|
| Encoding | PCM |
| Sample rate | 48000 Hz |
| Channels | 2 |
| Sample format | signed 16-bit little-endian |
| Sample-frame size | 4 bytes |

M6 does not add JavaFX, JNA, WASAPI, Android, UDP Discovery, a wire message, or
an adaptive jitter-buffer algorithm.

## 2. Decisions

- Each active Desktop Session owns one `AudioRenderer`.
- A valid handshake starts both `AudioPipeline` and its Renderer.
- The Renderer has one dedicated platform thread; it never runs on a Netty
  EventLoop.
- Production timing uses monotonic absolute deadlines, not repeated relative
  sleeps.
- The default period is 10 ms: 480 sample frames and 1920 bytes.
- The default startup prebuffer is 60 ms: 2880 sample frames and 11520 bytes.
- The existing default Pipeline capacity remains 100 ms / 19200 bytes.
- Any short period read is completed with signed-PCM silence (`0x00`) and
  returns the Renderer to prebuffering for the stable profile.
- Packet ingress and render consumption remain non-waiting. Lifecycle methods
  may coordinate outside the render hot path.
- Renderer shutdown initiated by a Session is asynchronous and idempotent.
- Protocol v1 and every wire layout remain unchanged.

## 3. Component model

Production types live below `io.audiobridge.desktop.audio.renderer`.

### 3.1 AudioRenderer

```java
public interface AudioRenderer {
    void start();
    CompletableFuture<Void> stop();
    CompletableFuture<Void> termination();
    RendererMetrics metrics();
}
```

`start()` creates at most one thread. Repeated calls while started or after a
terminal state do not create another thread. `stop()` only signals the thread
and returns the same termination future exposed by `termination()`; it never
joins from the caller. Calling `stop()` before `start()` moves directly to
`STOPPED`. Repeated stop calls are harmless.

The termination future completes normally when the thread has ended in either
`STOPPED` or `FAILED`. Failure is reported through the failure listener and
immutable metrics, so application shutdown is still able to finish resource
cleanup without masking the original Renderer failure in a second exception.

### 3.2 AudioRendererFactory

```java
public interface AudioRendererFactory {
    AudioRenderer create(
            String sessionId,
            AudioPipeline pipeline,
            Consumer<Throwable> failureListener
    );
}
```

`SessionManager` receives a factory. Its normal constructor supplies the
`SimulatedAudioRenderer` factory; tests may inject a deterministic factory.
The network layer depends only on this interface and never calls an audio
device.

The failure listener is called only for unexpected thread failure, never for
normal stop. `SessionManager` posts the corresponding `PIPELINE_ERROR` back to
the owning Channel EventLoop before closing the Channel. A Renderer thread
must not mutate `AudioSession` directly.

### 3.3 RendererConfig

`RendererConfig` is immutable and contains:

- `periodFrames`
- `prebufferFrames`
- `rebufferOnUnderflow`
- `maxParkSliceNanos`

Derived byte counts use exact arithmetic and must align to the configured PCM
sample-frame size. The prebuffer must be at least one period. Period and
prebuffer values are validated by the config; the Renderer constructor also
rejects a prebuffer larger than its Pipeline capacity.

The stable default is 480 period frames, 2880 prebuffer frames, rebuffering
enabled, and a maximum park slice of 1 ms so stop signals are observed without
waiting an entire long deadline.

### 3.4 RendererState

```text
NEW
PREBUFFERING
RUNNING
STOPPING
STOPPED
FAILED
```

Valid flow:

```text
NEW -> PREBUFFERING -> RUNNING
RUNNING -> PREBUFFERING        short read in stable mode
NEW -> STOPPED                stopped before start
PREBUFFERING/RUNNING -> STOPPING -> STOPPED
PREBUFFERING/RUNNING/STOPPING -> FAILED
```

`STOPPED` and `FAILED` are terminal. State writes are internal to the Renderer
lifecycle and render thread; callers receive immutable snapshots.

### 3.5 SimulatedPcmOutput

The Renderer sends exactly one complete period to a small output boundary:

```java
public interface PcmOutput {
    void write(byte[] pcm, int offset, int length);
}
```

M6 production uses `DiscardingPcmOutput`, which returns immediately and retains
no reference to the array. Tests use a recording output to verify that the
unread suffix is zero-filled. The contract requires a non-blocking write and
forbids retaining or mutating the supplied buffer. This is a testable M6
boundary, not a commitment that the future WASAPI integration must use the
same call shape.

## 4. Render loop and timing

The Renderer allocates one period-sized `byte[]` during construction. The
normal cycle performs no temporary byte-array allocation and no per-cycle log.
`AudioPipeline`/`PcmRingBuffer` therefore expose non-allocating current
occupancy and fixed-capacity accessors for the render loop. The loop does not
poll the allocating `metrics()` snapshot to make prebuffer decisions.

### 4.1 Prebuffering

After `start()`, the thread enters `PREBUFFERING`. It observes the Pipeline
buffer level at scheduled cadence but does not consume PCM until the configured
threshold is reached. Each prebuffering period writes one complete silent
period to `PcmOutput`, preserving continuous simulated device cadence.

Once the threshold is reached, the same cycle may read and render PCM and the
state becomes `RUNNING`.

### 4.2 Running cycle

For every period:

1. Read at most `periodBytes` from `AudioPipeline` into the reusable buffer.
2. If fewer bytes are returned, fill the unread suffix with zero.
3. Send exactly `periodBytes` to `PcmOutput`.
4. Update cumulative counters and buffer-level statistics.
5. When stable-mode rebuffering is enabled and the read was short, enter
   `PREBUFFERING` for the next cycle.

The Renderer never asks `AudioPipeline` to generate silence. Short reads caused
by an empty buffer and by RingBuffer lock contention have the same output
behavior; the underlying Pipeline metrics retain their distinct accounting.

### 4.3 Absolute deadlines

The production loop uses `System.nanoTime()` and:

```text
nextDeadline = initialNow + period
nextDeadline += period after each normal cycle
```

A wait strategy parks only until the next deadline, in slices no larger than
`maxParkSliceNanos`, rechecking the stop signal between slices. If wake-up is at
least one full period late, the Renderer records one deadline miss and anchors
the next deadline to `now + period`. It does not issue multiple immediate reads
to catch up, because burst consumption would create an artificial underflow and
does not model an audio device.

Clock and wait behavior are injected behind package-private collaborators.
Production uses the system monotonic clock and `LockSupport.parkNanos`; tests
use a manually advanced clock and latch-driven waits.

### 4.4 Jitter injection

`JitterSource` returns a non-negative extra delay for each scheduled cycle.
The no-jitter implementation returns zero without allocation. Tests and
benchmarks may use a deterministic sequence or seeded bounded generator.
Injected jitter changes wake-up time, not PCM sample rate, requested bytes, or
period size.

## 5. Session and application lifecycle

`SessionManager.open()` creates the Pipeline, failure callback, Renderer, and
`AudioSession` before publishing the `ChannelId -> ManagedSession` mapping.
The Renderer remains `NEW` until a handshake is accepted.

`AudioSession.onHandshake()` starts the Pipeline first and the Renderer second.
If Renderer startup throws, the Session records a pipeline error, signals both
components to stop, enters `FAILED`, and the Channel is closed by its handler.

Normal close, protocol failure, and pipeline failure all call Renderer
`stop()` without waiting and stop the Pipeline idempotently. Session state
changes remain on the Channel EventLoop.

`SessionManager` tracks Renderer termination futures even after removing a
Channel from the active map. Natural `channelInactive` therefore releases the
active Session mapping immediately while still making in-progress thread
termination visible to application shutdown. `closeAll()` aggregates:

- active Channel close completion;
- every active Session Renderer termination; and
- Renderer terminations already in progress after earlier disconnects.

`AudioServer.stop()` remains the only application boundary that waits for the
aggregate future, and it must run outside every Netty EventLoop. EventLoop code
never joins a Renderer thread.

## 6. Metrics and report

`RendererMetrics` is an immutable snapshot containing at least:

- Renderer state and thread-alive flag
- render cycle count
- prebuffer cycle count
- PCM bytes requested and actually read
- silence bytes written
- underflow count
- rebuffer count
- deadline-miss count
- maximum deadline lateness
- current, minimum, maximum, and arithmetic-mean buffer bytes
- start and stop monotonic timestamps
- failure reason

Before the first sample, minimum/mean buffer values are reported as zero rather
than sentinel values. Counters use atomics or single-writer fields with safe
snapshot visibility. Metric snapshots may allocate; the render cycle may not.

`RendererBenchmarkReport` combines Renderer, Pipeline, RingBuffer, JVM heap,
elapsed-time, and thread-count observations into a concise human-readable
summary. Heap readings are observations rather than a bit-exact leak proof.

## 7. Test strategy

### 7.1 Unit and deterministic lifecycle tests

Tests cover:

- format/config validation and exact byte derivation;
- start/stop/termination idempotency, including stop before start;
- no consumption below prebuffer threshold;
- transition to running at the exact threshold;
- exact period reads;
- partial and empty reads with a zero-filled suffix;
- stable-mode rebuffer after a short read;
- deterministic jitter and deadline-miss accounting;
- one reusable output buffer on the hot path;
- output/failure exceptions and terminal cleanup;
- Session handshake start, normal inactive stop, protocol failure stop, and
  Renderer failure routed through the Channel EventLoop;
- `closeAll()` waiting for Renderer termination only at the application
  boundary.

Timing-sensitive tests advance a manual clock or use latches/futures with a
finite timeout. They do not assert correctness by sleeping for an estimated
wall-clock interval.

### 7.2 Concurrent short profile

The default Desktop test suite runs a bounded producer/Renderer test that
processes at least 100000 sample frames with deterministic frame patterns and
jitter. It verifies:

- every output length is sample-frame aligned;
- non-silence frames are complete and untorn;
- the RingBuffer never exceeds fixed capacity;
- explicit overflow/contention loss is permitted and accounted;
- Renderer/Pipeline shutdown completes within a finite timeout;
- no Renderer thread remains alive after completion.

### 7.3 Extended profile

Gradle exposes a separate `desktopExtendedTest` task using the JUnit tag
`extended`; normal `test` excludes that tag. The duration is configurable by a
system property and defaults to 30 minutes. The profile uses production timing,
bounded deterministic jitter, periodic JVM memory/thread sampling, and emits a
`RendererBenchmarkReport`.

The extended profile fails for deadlock, uncaught failure, buffer-capacity
violation, surviving Renderer threads, corrupted frames, or a sustained
post-warmup heap-growth trend. The initial rule requires at least eight
post-warmup samples and reports a failure only when every successive used-heap
sample is larger than the previous sample and total growth exceeds both 16 MiB
and 25 percent of the first post-warmup sample. This deliberately detects an
obvious retained-growth pattern without treating ordinary JVM heap expansion
as a bit-exact leak result. Because heap measurements depend on JVM ergonomics,
the full sample series remains part of the report and any future threshold
change must be justified by recorded runs.

## 8. Documentation and validation

Implementation updates:

- `docs/02-architecture/03-ThreadModel.md`
- `docs/02-architecture/05-AudioPipeline.md`
- `docs/04-desktop/03-DesktopClassDesign.md`
- `docs/00-project/01-CurrentStatus.md`

No protocol document changes are required because the wire format is unchanged.

Required completion commands:

```powershell
.\gradlew.bat clean build --rerun-tasks
.\gradlew.bat :protocol:test --rerun-tasks
.\gradlew.bat :desktop-app:test --rerun-tasks
.\gradlew.bat :desktop-app:desktopExtendedTest -Daudiobridge.extendedDurationMinutes=<minutes>
git diff --check
```

The completion report distinguishes deterministic/short-profile results from
the actual duration and outcome of any extended run. It does not claim WASAPI,
real-device, or listening validation.

## 9. Acceptance criteria

- A legal Session handshake starts one Renderer thread.
- Session close/failure stops it without blocking the Netty EventLoop.
- The Renderer consumes exactly 1920 bytes every 10 ms in the default running
  profile and provides silence for every missing byte.
- Startup/rebuffer thresholds remain bounded, aligned, and configurable.
- Normal render cycles allocate no temporary byte array.
- Buffer capacity never grows and observed level never exceeds capacity.
- Short and extended profiles are separate and produce readable statistics.
- Stop and application shutdown leave no Renderer thread alive.
- Full build and all default tests pass with no wire-protocol change.
