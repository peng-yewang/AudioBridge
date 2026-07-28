# Simulated Renderer and Buffer Benchmark Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add one deterministic, bounded, real-cadence simulated PCM Renderer per Desktop Session and verify prebuffering, silence fill, jitter handling, lifecycle cleanup, and sustained bounded operation before WASAPI work begins.

**Architecture:** A Session-created `SimulatedAudioRenderer` consumes the existing `AudioPipeline` from one dedicated platform thread. The Renderer uses an absolute monotonic deadline loop, a single reusable period buffer, an injected non-blocking `PcmOutput`, and non-blocking stop signals; Session state remains owned by the Netty EventLoop. Deterministic clock/wait collaborators make timing tests independent of wall-clock sleeps.

**Tech Stack:** Java 21, Netty 4.1.108.Final, Gradle 8.14, JUnit 5.10.2

## Global Constraints

- Work only on `feature/simulated-renderer`, based on merged `develop` commit `511c66d`.
- Fixed PCM remains 48000 Hz, two channels, signed 16-bit little-endian, four bytes per sample frame.
- Default render period is 480 frames / 1920 bytes / 10 ms.
- Default prebuffer is 2880 frames / 11520 bytes / 60 ms; Pipeline capacity remains 19200 bytes / 100 ms.
- Do not change a wire field, message type, or protocol version.
- Do not add JavaFX, JNA, WASAPI, Android, or UDP Discovery.
- Netty EventLoop code may signal Renderer start/stop but may not join or block on a Renderer thread.
- Renderer and RingBuffer hot paths may not allocate temporary `byte[]`, log per cycle, or wait for PCM data.
- Every queue, buffer, and retained sample collection must remain bounded.
- Default tests must not depend on estimated `Thread.sleep` timing; use clocks, latches, futures, and finite timeouts.
- Extended tests use the `extended` JUnit tag and do not run in the default `test` task.

## File map

Create production files:

- `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/AudioRenderer.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/AudioRendererFactory.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/RendererConfig.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/RendererState.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/RendererMetrics.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/PcmOutput.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/DiscardingPcmOutput.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/JitterSource.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/RendererClock.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/RenderWaitStrategy.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/ParkingRenderWaitStrategy.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/PcmRenderCycle.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/SimulatedAudioRenderer.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/RendererBenchmarkReport.java`

Modify production files:

- `desktop-app/src/main/java/io/audiobridge/desktop/audio/buffer/PcmRingBuffer.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/pipeline/AudioPipeline.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/session/AudioSession.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/session/SessionMetrics.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/session/SessionManager.java`

Create tests:

- `desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer/RendererConfigTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer/SimulatedAudioRendererCycleTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer/SimulatedAudioRendererLifecycleTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer/SimulatedRendererConcurrencyTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer/SimulatedRendererExtendedTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer/RendererBenchmarkReportTest.java`

Modify tests/configuration:

- `desktop-app/src/test/java/io/audiobridge/desktop/audio/buffer/PcmRingBufferTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/audio/pipeline/AudioPipelineTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/session/AudioSessionTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/session/SessionManagerTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/handler/AudioChannelHandlerTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/network/AudioServerTest.java`
- `desktop-app/build.gradle`

Update documentation:

- `docs/02-architecture/03-ThreadModel.md`
- `docs/02-architecture/05-AudioPipeline.md`
- `docs/04-desktop/03-DesktopClassDesign.md`
- `docs/00-project/01-CurrentStatus.md`

---

### Task 1: Non-allocating occupancy access and Renderer value types

**Files:**
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/audio/buffer/PcmRingBuffer.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/audio/pipeline/AudioPipeline.java`
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/RendererConfig.java`
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/RendererState.java`
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/RendererMetrics.java`
- Test: `desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer/RendererConfigTest.java`
- Modify test: `desktop-app/src/test/java/io/audiobridge/desktop/audio/buffer/PcmRingBufferTest.java`
- Modify test: `desktop-app/src/test/java/io/audiobridge/desktop/audio/pipeline/AudioPipelineTest.java`

**Interfaces:**
- Produces: `PcmRingBuffer.capacityBytes()`, `PcmRingBuffer.bufferedBytes()`
- Produces: `AudioPipeline.format()`, `AudioPipeline.capacityBytes()`, `AudioPipeline.bufferedBytes()`
- Produces: `RendererConfig.stableDefault()`, `periodBytes(PcmAudioFormat)`, `prebufferBytes(PcmAudioFormat)`, `validateFor(PcmAudioFormat, int)`
- Produces: `RendererState` and immutable `RendererMetrics`

- [ ] **Step 1: Write failing accessor and config tests**

```java
@Test
void stableDefaultsDeriveExactAlignedByteCounts() {
    RendererConfig config = RendererConfig.stableDefault();
    assertAll(
            () -> assertEquals(480, config.periodFrames()),
            () -> assertEquals(2_880, config.prebufferFrames()),
            () -> assertEquals(1_920, config.periodBytes(PcmAudioFormat.DESKTOP_PCM)),
            () -> assertEquals(11_520, config.prebufferBytes(PcmAudioFormat.DESKTOP_PCM)),
            () -> assertDoesNotThrow(() -> config.validateFor(
                    PcmAudioFormat.DESKTOP_PCM, 19_200
            ))
    );
}

@Test
void occupancyAccessorsDoNotRequireMetricsSnapshots() {
    AudioPipeline pipeline = new AudioPipeline(PcmAudioFormat.DESKTOP_PCM, 19_200);
    pipeline.start();
    pipeline.accept(audio(new byte[3_840]));
    assertEquals(19_200, pipeline.capacityBytes());
    assertEquals(3_840, pipeline.bufferedBytes());
    assertEquals(PcmAudioFormat.DESKTOP_PCM, pipeline.format());
}
```

Add literal validation cases for zero period, prebuffer smaller than one
period, non-positive park slice, arithmetic overflow, and prebuffer larger
than Pipeline capacity.

- [ ] **Step 2: Run focused tests and verify missing-symbol failures**

```powershell
.\gradlew.bat :desktop-app:test --tests "*RendererConfigTest" --tests "*PcmRingBufferTest" --tests "*AudioPipelineTest" --rerun-tasks
```

Expected: test compilation fails because Renderer types and accessors do not
exist.

- [ ] **Step 3: Implement non-allocating accessors and immutable types**

Use direct final/volatile field reads for occupancy accessors. `RendererConfig`
uses `Math.multiplyExact`; `validateFor` rejects a prebuffer above capacity.
Define `RendererMetrics` with the exact fields approved by the design:

```java
public record RendererMetrics(
        RendererState state,
        boolean threadAlive,
        long renderCycleCount,
        long prebufferCycleCount,
        long requestedPcmBytes,
        long readPcmBytes,
        long silenceBytes,
        long underflowCount,
        long rebufferCount,
        long deadlineMissCount,
        long maximumDeadlineLatenessNanos,
        int currentBufferBytes,
        int minimumBufferBytes,
        int maximumBufferBytes,
        double averageBufferBytes,
        long startedAtNanos,
        long stoppedAtNanos,
        String failureReason
) {}
```

- [ ] **Step 4: Run focused tests and verify green**

Run the Step 2 command. Expected: all selected tests pass.

- [ ] **Step 5: Commit Task 1**

```powershell
git add desktop-app/src/main/java/io/audiobridge/desktop/audio desktop-app/src/test/java/io/audiobridge/desktop/audio
git commit -m "feat(desktop): define renderer timing and metrics contracts"
```

---

### Task 2: Deterministic render-cycle engine and silence output

**Files:**
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/AudioRenderer.java`
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/PcmOutput.java`
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/DiscardingPcmOutput.java`
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/JitterSource.java`
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/RendererClock.java`
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/RenderWaitStrategy.java`
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/ParkingRenderWaitStrategy.java`
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/PcmRenderCycle.java`
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/SimulatedAudioRenderer.java`
- Test: `desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer/SimulatedAudioRendererCycleTest.java`

**Interfaces:**
- Consumes: Task 1 Pipeline occupancy accessors, `RendererConfig`, `RendererMetrics`
- Produces: `AudioRenderer.start()`, `stop()`, `termination()`, `metrics()`
- Produces: package-private `PcmRenderCycle.begin()` and `renderPeriod()` used
  by both the real Renderer loop and deterministic tests

- [ ] **Step 1: Write failing deterministic cycle tests**

Create a recording `PcmOutput` that copies each supplied period inside the test.
Cover these literal behaviors:

```java
@Test
void reachesRunningAtExactPrebufferAndRendersOnePeriod() {
    Fixture fixture = fixture();
    fixture.pipeline().start();
    fixture.pipeline().accept(audio(patternedPcm(11_520)));
    fixture.cycle().begin();

    fixture.cycle().renderPeriod();

    assertEquals(RendererState.RUNNING, fixture.cycle().state());
    assertEquals(1_920, fixture.cycle().readPcmBytes());
    assertArrayEquals(firstPatternedPeriod(), fixture.output().lastPeriod());
}

@Test
void shortReadZeroFillsSuffixAndReentersPrebuffering() {
    // Prebuffer exactly one period, run it, then leave only one 4-byte frame.
    // The next output must contain that frame followed by 1916 literal zero bytes.
    // State becomes PREBUFFERING and underflow/rebuffer counts each become one.
}
```

Also test below-threshold full-silence output, empty read, exact output length,
no rebuffer when the config disables it, output exception failure, minimum/
maximum/average occupancy, and reuse of the identical period-array reference.

- [ ] **Step 2: Run the cycle test and verify failure**

```powershell
.\gradlew.bat :desktop-app:test --tests "*SimulatedAudioRendererCycleTest" --rerun-tasks
```

Expected: compilation fails because Renderer/output types are absent.

- [ ] **Step 3: Implement the output/timing contracts and cycle behavior**

Use these signatures:

```java
public interface PcmOutput {
    void write(byte[] pcm, int offset, int length);
}

@FunctionalInterface
public interface JitterSource {
    long delayNanos(long cycleIndex);
    static JitterSource none() { return ignored -> 0L; }
}

interface RendererClock { long nanoTime(); }

interface RenderWaitStrategy {
    void awaitUntil(long deadlineNanos, RendererClock clock, BooleanSupplier stopRequested);
}
```

`PcmRenderCycle` is a real production component owned by
`SimulatedAudioRenderer`; its `begin()` and `renderPeriod()` methods are called
by the production render loop. Its constructor allocates one `periodBytes`
array. `renderPeriod` uses
`Arrays.fill(periodBuffer, readBytes, periodBytes, (byte) 0)` only for a short
read and always calls output with exactly `periodBytes`. It updates numeric
fields without allocating a metrics record. The outer Renderer builds the
immutable `RendererMetrics` snapshot only when `metrics()` is requested.

- [ ] **Step 4: Run cycle tests and verify green**

Run the Step 2 command. Expected: all cycle tests pass.

- [ ] **Step 5: Commit Task 2**

```powershell
git add desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer
git commit -m "feat(desktop): implement deterministic simulated render cycles"
```

---

### Task 3: Absolute-deadline thread lifecycle and jitter

**Files:**
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/SimulatedAudioRenderer.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/ParkingRenderWaitStrategy.java`
- Test: `desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer/SimulatedAudioRendererLifecycleTest.java`

**Interfaces:**
- Consumes: Task 2 deterministic cycle behavior
- Produces: exactly-one-thread lifecycle and absolute-deadline scheduling

- [ ] **Step 1: Write failing lifecycle/timing tests**

Use a manual atomic clock and latch-driven wait strategy. Tests must assert:

- repeated `start()` creates one named `audiobridge-render-<sessionId>` thread;
- `stop()` before start returns a completed termination future and `STOPPED`;
- repeated `stop()` returns the same future;
- running stop completes within a five-second JUnit timeout and leaves no live
  Renderer thread;
- deadlines advance by literal 10 ms increments when on time;
- a wake-up at least 10 ms late records one miss and reanchors to `now + 10 ms`;
- deterministic jitter changes wait deadlines but never period bytes;
- wait/output exceptions result in `FAILED`, one failure-listener call, and a
  normally completed termination future.

```java
assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
    renderer.start();
    waitStrategy.awaitFirstDeadline();
    CompletableFuture<Void> first = renderer.stop();
    assertSame(first, renderer.stop());
    first.join();
    assertEquals(RendererState.STOPPED, renderer.metrics().state());
    assertFalse(renderer.metrics().threadAlive());
});
```

- [ ] **Step 2: Run lifecycle tests and verify failure**

```powershell
.\gradlew.bat :desktop-app:test --tests "*SimulatedAudioRendererLifecycleTest" --rerun-tasks
```

Expected: lifecycle/deadline assertions fail because Task 2 has no completed
thread loop.

- [ ] **Step 3: Implement the absolute-deadline loop**

The loop waits for `initialNow + periodNanos`, adds one period after an on-time
cycle, and reanchors to `now + periodNanos` when lateness is at least one full
period. Add non-negative jitter using `Math.addExact`. Production parking uses
at most `maxParkSliceNanos` per call and rechecks stop between slices.

Synchronize only lifecycle transitions; never hold a monitor while waiting,
reading Pipeline PCM, or calling output. Store the thread reference before
starting it and clear the alive metric in `finally` before completing the
termination future.

- [ ] **Step 4: Run all Renderer unit tests and verify green**

```powershell
.\gradlew.bat :desktop-app:test --tests "io.audiobridge.desktop.audio.renderer.*" --rerun-tasks
```

- [ ] **Step 5: Commit Task 3**

```powershell
git add desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer
git commit -m "feat(desktop): add renderer thread and absolute timing"
```

---

### Task 4: Session-owned Renderer integration

**Files:**
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/AudioRendererFactory.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/session/AudioSession.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/session/SessionMetrics.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/session/SessionManager.java`
- Modify tests: `desktop-app/src/test/java/io/audiobridge/desktop/session/AudioSessionTest.java`
- Modify tests: `desktop-app/src/test/java/io/audiobridge/desktop/session/SessionManagerTest.java`
- Modify tests: `desktop-app/src/test/java/io/audiobridge/desktop/handler/AudioChannelHandlerTest.java`
- Modify tests: `desktop-app/src/test/java/io/audiobridge/desktop/network/AudioServerTest.java`

**Interfaces:**
- Consumes: `AudioRenderer` and `SimulatedAudioRenderer`
- Produces: `AudioSession.rendererTermination()` and Renderer metrics nested in `SessionMetrics`
- Produces: default/injected `SessionManager` Renderer factory

- [ ] **Step 1: Write failing Session integration tests**

Implement a test `ControllableAudioRenderer` whose termination future completes
only when the test permits it. Assert:

```java
@Test
void handshakeStartsPipelineAndRendererExactlyOnce() {
    ControllableAudioRenderer renderer = new ControllableAudioRenderer();
    AudioSession session = session(renderer);
    session.onHandshake(handshake());
    assertEquals(SessionState.READY, session.state());
    assertEquals(1, renderer.startCount());
}

@Test
void closeAllDoesNotCompleteUntilChannelAndRendererHaveTerminated() {
    // Open and handshake an EmbeddedChannel using an injected factory.
    // Call closeAll, run EventLoop tasks, assert aggregate is incomplete.
    // Complete the fake Renderer termination and assert aggregate completes.
}
```

Add cases for renderer-start failure -> Session `FAILED`, protocol failure ->
non-blocking renderer stop, natural channel inactivity tracking termination,
renderer background failure posted to EventLoop -> pipeline error + Channel
close, and multiple Sessions terminating independently.

- [ ] **Step 2: Run Session/handler tests and verify failure**

```powershell
.\gradlew.bat :desktop-app:test --tests "io.audiobridge.desktop.session.*" --tests "io.audiobridge.desktop.handler.*" --tests "*AudioServerTest" --rerun-tasks
```

Expected: compilation fails because Session has no Renderer contract.

- [ ] **Step 3: Implement factory, ownership, and termination tracking**

Use the approved factory signature:

```java
public interface AudioRendererFactory {
    AudioRenderer create(
            String sessionId,
            AudioPipeline pipeline,
            Consumer<Throwable> failureListener
    );
}
```

The default manager factory creates a stable-config `SimulatedAudioRenderer`
with `DiscardingPcmOutput` and no jitter. `AudioSession.onHandshake` starts the
Pipeline before Renderer. Every terminal path signals Renderer stop and
Pipeline stop without waiting.

Maintain a concurrent set of in-progress Renderer termination futures in
`SessionManager`. Remove each future from the set on completion. `closeAll`
must include both sessions found in its active snapshot and terminations
already tracked after natural disconnect. Complete each managed close only
after Channel close and Renderer termination.

Renderer failure listeners submit one task to the owning EventLoop. That task
checks that the same Session is still active, marks `PIPELINE_ERROR`, and
closes the Channel. It never executes Session state mutation on the Renderer
thread.

- [ ] **Step 4: Run all Desktop tests and verify green**

```powershell
.\gradlew.bat :desktop-app:test --rerun-tasks
```

- [ ] **Step 5: Commit Task 4**

```powershell
git add desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer desktop-app/src/main/java/io/audiobridge/desktop/session desktop-app/src/test/java/io/audiobridge/desktop/session desktop-app/src/test/java/io/audiobridge/desktop/handler desktop-app/src/test/java/io/audiobridge/desktop/network
git commit -m "feat(desktop): attach renderer lifecycle to sessions"
```

---

### Task 5: Short concurrency profile, extended profile, and report

**Files:**
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/RendererBenchmarkReport.java`
- Create test: `desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer/RendererBenchmarkReportTest.java`
- Create test: `desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer/SimulatedRendererConcurrencyTest.java`
- Create test: `desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer/SimulatedRendererExtendedTest.java`
- Modify: `desktop-app/build.gradle`

**Interfaces:**
- Consumes: Renderer/Pipeline metrics and termination futures
- Produces: `RendererBenchmarkReport.format()` and Gradle `desktopExtendedTest`

- [ ] **Step 1: Write failing report and short-profile tests**

The report test uses literal data and checks a concise multiline result that
contains elapsed time, rendered/read/silence bytes, underflow/rebuffer,
overflow/contention, min/mean/max buffer, heap delta, and thread delta.

The short concurrency test uses a deterministic scheduler, one producer, and
one Renderer for at least 100000 sample frames. Encode a monotonically
increasing 24-bit frame ID plus checksum in each four-byte frame. A bounded
recording output validates alignment, checksum, and strictly increasing
non-silence IDs while retaining no more than one period. Gaps are allowed only
when RingBuffer metrics account for dropped bytes.

Wrap the test in a 15-second preemptive timeout and assert final capacity,
termination, and no live Renderer thread.

- [ ] **Step 2: Run short/report tests and verify failure**

```powershell
.\gradlew.bat :desktop-app:test --tests "*RendererBenchmarkReportTest" --tests "*SimulatedRendererConcurrencyTest" --rerun-tasks
```

Expected: missing report and profile support cause compilation failures.

- [ ] **Step 3: Implement report and short profile**

`RendererBenchmarkReport` is immutable and accepts explicit heap/thread samples
instead of invoking GC or sampling from `format()`. Formatting uses stable
field labels so human and CI logs remain readable. Keep all data collections
in test/benchmark code bounded.

- [ ] **Step 4: Add the extended tag/task and real-time profile**

Configure Gradle:

```groovy
test {
    useJUnitPlatform {
        excludeTags "extended"
    }
}

tasks.register("desktopExtendedTest", Test) {
    group = "verification"
    description = "Runs the extended simulated renderer stability profile."
    testClassesDirs = sourceSets.test.output.classesDirs
    classpath = sourceSets.test.runtimeClasspath
    useJUnitPlatform {
        includeTags "extended"
    }
    systemProperty "audiobridge.extendedDurationMinutes",
            System.getProperty("audiobridge.extendedDurationMinutes", "30")
}
```

The `@Tag("extended")` test uses production clock/parking, bounded seeded
jitter, `MemoryMXBean`, and `ThreadMXBean`. It samples at a fixed bounded count,
prints the report, and applies the exact retained-growth rule from the design:
at least eight post-warmup samples, every sample strictly increasing, and total
growth exceeding both 16 MiB and 25 percent of the first post-warmup sample.

- [ ] **Step 5: Run default tests and a bounded local extended smoke profile**

```powershell
.\gradlew.bat :desktop-app:test --rerun-tasks
.\gradlew.bat :desktop-app:desktopExtendedTest -Daudiobridge.extendedDurationMinutes=1 --rerun-tasks
```

Expected: both tasks pass, the extended task prints a report for an actual
one-minute run, and default test XML contains no excluded-test skip.

- [ ] **Step 6: Commit Task 5**

```powershell
git add desktop-app/build.gradle desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer
git commit -m "test(desktop): add renderer stability profiles"
```

---

### Task 6: Documentation, full verification, independent review, and PR

**Files:**
- Modify: `docs/02-architecture/03-ThreadModel.md`
- Modify: `docs/02-architecture/05-AudioPipeline.md`
- Modify: `docs/04-desktop/03-DesktopClassDesign.md`
- Modify: `docs/00-project/01-CurrentStatus.md`

**Interfaces:**
- Consumes: actual implementation and measured test/profile results from Tasks 1-5
- Produces: audited M6 handoff and feature PR to `develop`

- [ ] **Step 1: Synchronize architecture and CurrentStatus**

Document one Renderer thread per Session, 10 ms periods, 60 ms prebuffer,
stable rebuffering, silence ownership, non-blocking EventLoop stop, asynchronous
termination aggregation, metrics, short/extended profile distinction, exact
commands, actual test totals, and measured one-minute profile data. Keep
HandshakeResponse, WASAPI, Android, Discovery, and real-device playback listed
as unimplemented.

- [ ] **Step 2: Run the required verification commands**

```powershell
.\gradlew.bat clean build --rerun-tasks
.\gradlew.bat :protocol:test --rerun-tasks
.\gradlew.bat :desktop-app:test --rerun-tasks
.\gradlew.bat :desktop-app:desktopExtendedTest -Daudiobridge.extendedDurationMinutes=1 --rerun-tasks
git diff --check
```

Count all JUnit XML suites/tests/failures/errors/skips. Inspect `git status`,
the complete diff from `develop`, unexpected dependencies, sensitive paths,
and surviving `audiobridge-render-*` threads in tests.

- [ ] **Step 3: Request an independent read-only review**

Review against the approved design with focus on absolute-deadline math,
prebuffer/rebuffer transitions, zero-fill correctness, hot-path allocation,
EventLoop non-blocking behavior, Session termination races, bounded benchmark
collections, and false-positive memory assertions. Fix every Critical or
Important issue with a failing regression test first, then rerun Step 2.

- [ ] **Step 4: Commit the synchronized docs and any review fixes**

```powershell
git add .
git commit -m "docs(desktop): record simulated renderer validation"
```

- [ ] **Step 5: Push and create a draft PR**

```powershell
git push -u origin feature/simulated-renderer
```

Create a draft PR from `feature/simulated-renderer` to `develop`. Include the
actual test totals, one-minute profile measurements, independent review result,
no-wire-change statement, and remaining risk that no real audio device or
listening test has occurred. Do not merge the PR.
