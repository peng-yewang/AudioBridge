# Desktop Audio Core Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add an explicit Desktop session lifecycle and a bounded, measurable PCM receive pipeline without UI or native audio output.

**Architecture:** Netty routes decoded packets to an `AudioSession` selected by `ChannelId`. The session owns an `AudioPipeline`, which validates fixed-format PCM and bridges the Netty producer to a future renderer consumer through a fixed byte-array ring buffer protected by a non-fair `ReentrantLock`; normal read/write operations use `tryLock`.

**Tech Stack:** Java 21, Netty 4.1.108.Final, Gradle 8.14, JUnit 5.10.2

## Global Constraints

- Work only on `feature/desktop-audio-core`, based on pushed `develop` commit `1c882b5`.
- Do not commit, push, merge, or modify `main` during this task.
- Do not implement JavaFX, JNA, WASAPI, Android, or UDP Discovery.
- Do not add or overload a Wire v1 message; the six-byte `HANDSHAKE` remains request-only.
- Accept only PCM 48000 Hz, two channels, signed 16-bit little-endian, four bytes per sample frame.
- Netty EventLoop code must not wait for ring-buffer locks or call audio-device APIs.
- Normal ring-buffer read/write paths must not allocate temporary `byte[]` instances.

## File Map

Production files to create:

- `desktop-app/src/main/java/io/audiobridge/desktop/audio/PcmAudioFormat.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/buffer/PcmRingBuffer.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/buffer/PcmRingBufferMetrics.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/pipeline/AudioPipeline.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/pipeline/AudioPipelineMetrics.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/session/SessionState.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/session/SessionEvent.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/session/SessionMetrics.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/session/SessionException.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/session/AudioSession.java`

Production files to modify:

- `desktop-app/src/main/java/io/audiobridge/desktop/session/SessionManager.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/handler/AudioChannelHandler.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/application/ApplicationContext.java`

Test files to create or modify:

- `desktop-app/src/test/java/io/audiobridge/desktop/audio/PcmAudioFormatTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/audio/buffer/PcmRingBufferTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/audio/buffer/PcmRingBufferConcurrencyTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/audio/pipeline/AudioPipelineTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/session/AudioSessionTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/session/SessionManagerTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/handler/AudioChannelHandlerTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/network/AudioServerTest.java`

---

### Task 1: Immutable PCM Format and Bounded Ring Buffer

**Interfaces:**

```java
public record PcmAudioFormat(int sampleRate, int channels, int bitDepth,
                             boolean signed, ByteOrder byteOrder) {
    public static final PcmAudioFormat DESKTOP_PCM =
            new PcmAudioFormat(48000, 2, 16, true, ByteOrder.LITTLE_ENDIAN);
    public int frameSizeBytes();
}

public final class PcmRingBuffer {
    public PcmRingBuffer(int capacityBytes, int frameSizeBytes);
    public int write(byte[] source, int offset, int length);
    public int read(byte[] destination, int offset, int length);
    public void clear();
    public PcmRingBufferMetrics metrics();
}
```

- [ ] **Step 1: Write failing `PcmAudioFormatTest` and `PcmRingBufferTest` cases.**

The tests must assert empty read, basic read/write, exact full capacity,
wraparound, overflow keeping newest complete frames, oversized input keeping
only its newest aligned suffix, underflow count, alignment validation, bounds
validation, repeated wraparound, and idempotent clear.

```java
@Test
void overflowKeepsNewestCompleteFrames() {
    PcmRingBuffer buffer = new PcmRingBuffer(8, 4);
    assertEquals(8, buffer.write(frames(1, 2), 0, 8));
    assertEquals(4, buffer.write(frames(3), 0, 4));
    byte[] output = new byte[8];
    assertEquals(8, buffer.read(output, 0, 8));
    assertArrayEquals(frames(2, 3), output);
    assertEquals(1, buffer.metrics().overflowCount());
    assertEquals(4, buffer.metrics().overflowDroppedBytes());
}
```

- [ ] **Step 2: Run the focused tests and verify missing-symbol failure.**

```powershell
.\gradlew.bat :desktop-app:test --tests "io.audiobridge.desktop.audio.*" --rerun-tasks
```

- [ ] **Step 3: Implement constructor validation and `frameSizeBytes()`.**

Reject non-positive rates/channels/depths, non-byte-aligned bit depths, null
byte order, arithmetic overflow, non-positive capacity, and capacity not
divisible by the sample-frame size.

- [ ] **Step 4: Implement the ring with one fixed `byte[]` and non-fair lock.**

Use `tryLock` in `read` and `write`. A failed producer acquisition returns zero
and adds the aligned input length to `contentionDroppedBytes`. A failed consumer
acquisition returns zero and increments `underflowCount`. Inside the lock, use
at most two `System.arraycopy` calls. Overflow advances the oldest aligned
bytes; an oversized input skips its oldest aligned prefix.

- [ ] **Step 5: Run the focused tests.**

```powershell
.\gradlew.bat :desktop-app:test --tests "io.audiobridge.desktop.audio.*" --rerun-tasks
```

Expected: all format and buffer tests pass.

---

### Task 2: Ring-Buffer Contention and SPSC Integrity

**Produces:** deterministic contention metrics and corruption detection across at least 100,000 frames.

- [ ] **Step 1: Add deterministic lock-contention tests.**

Provide a package-private lock-holding test hook or package-private lock
collaborator; do not use sleeps to manufacture contention. While another
thread holds the lock, assert `write` returns zero and charges the entire input
to `contentionDroppedBytes`, while `read` returns zero and increments
`underflowCount`.

- [ ] **Step 2: Add a bounded SPSC integrity test.**

```java
@Test
void preservesAlignedUntornFramesAcrossConcurrentProducerAndConsumer() {
    assertTimeoutPreemptively(Duration.ofSeconds(15), () -> {
        PcmRingBuffer buffer = new PcmRingBuffer(4096, 4);
        // One producer offers 100_000 four-byte frames. Bytes 0..2 contain
        // the monotonically increasing frame id and byte 3 its checksum.
        // One consumer reads aligned batches, validates count % 4 == 0,
        // checksum correctness, and strictly increasing ids. Gaps are legal.
        // A CountDownLatch starts both threads and both are joined.
    });
}
```

Implement the complete producer/consumer bodies in the test. Use
`Thread.onSpinWait()` after zero-byte operations and a producer-complete flag;
drain the final buffered data before exit.

- [ ] **Step 3: Run the concurrency test three times.**

```powershell
.\gradlew.bat :desktop-app:test --tests "*PcmRingBufferConcurrencyTest" --rerun-tasks
.\gradlew.bat :desktop-app:test --tests "*PcmRingBufferConcurrencyTest" --rerun-tasks
.\gradlew.bat :desktop-app:test --tests "*PcmRingBufferConcurrencyTest" --rerun-tasks
```

- [ ] **Step 4: Complete atomic metric visibility and high-water updates.**

Use immutable `PcmRingBufferMetrics` snapshots, `AtomicLong` cumulative
counters, and a volatile current buffered-byte snapshot. `metrics()` may
allocate its record; normal `read` and `write` may not allocate.

---

### Task 3: Audio Pipeline

**Interfaces:**

```java
public final class AudioPipeline {
    public void start();
    public void accept(AudioPacket packet);
    public int read(byte[] destination, int offset, int length);
    public void stop();
    public void reset();
    public AudioPipelineMetrics metrics();
}
```

- [ ] **Step 1: Write failing `AudioPipelineTest` cases.**

Assert successful aligned packet flow, sample-rate mismatch, channel mismatch,
unaligned PCM rejection, accept before start, accept after stop, idempotent
stop, reset clearing data/counters/sequence/timestamp, overflow propagation,
and underflow returning only actual bytes without generating silence.

```java
@Test
void rejectsInvalidAudioWithoutChangingTheBuffer() {
    AudioPipeline pipeline = pipeline(16);
    pipeline.start();
    assertThrows(IllegalArgumentException.class,
            () -> pipeline.accept(audio(44100, 2, new byte[4])));
    assertThrows(IllegalArgumentException.class,
            () -> pipeline.accept(audio(48000, 1, new byte[4])));
    assertThrows(IllegalArgumentException.class,
            () -> pipeline.accept(audio(48000, 2, new byte[6])));
    assertEquals(0, pipeline.metrics().buffer().bufferedBytes());
    assertEquals(3, pipeline.metrics().rejectedPacketCount());
}
```

- [ ] **Step 2: Run the focused test and verify failure.**

```powershell
.\gradlew.bat :desktop-app:test --tests "*AudioPipelineTest" --rerun-tasks
```

- [ ] **Step 3: Implement minimal lifecycle, validation, and metrics.**

Use a configured `PcmAudioFormat`, fixed-capacity `PcmRingBuffer`, volatile
running flag, accepted/rejected counters, and last accepted header sequence and
timestamp. Validate before writing. `reset` disables accepts, clears the ring,
and zeros every pipeline metric/time field.

- [ ] **Step 4: Run all audio package tests.**

```powershell
.\gradlew.bat :desktop-app:test --tests "io.audiobridge.desktop.audio.*" --rerun-tasks
```

---

### Task 4: AudioSession State Machine

**Interfaces:**

```java
public enum SessionState {
    CONNECTED, NEGOTIATING, READY, STREAMING, CLOSING, CLOSED, FAILED
}

public enum SessionEvent {
    HANDSHAKE_RECEIVED, HANDSHAKE_ACCEPTED, AUDIO_RECEIVED,
    CLOSE_REQUESTED, CHANNEL_INACTIVE, PROTOCOL_ERROR, PIPELINE_ERROR
}
```

`AudioSession` exposes event methods, `state()`, `pipeline()`, and immutable
`metrics()`, but no state setter.

- [ ] **Step 1: Write failing `AudioSessionTest` cases.**

Cover valid handshake to `READY`, first valid audio to `STREAMING`, every
unsupported handshake field, audio before handshake, duplicate handshake,
illegal transition, heartbeat activity, legal unsupported control warning and
metric without close, illegal-state control failure, normal inactive to
`CLOSED`, errors to `FAILED`, and repeated cleanup.

```java
@Test
void audioBeforeHandshakeFailsAndReleasesPipeline() {
    AudioSession session = session();
    assertThrows(SessionException.class,
            () -> session.onAudio(audio(48000, 2, new byte[4])));
    assertEquals(SessionState.FAILED, session.state());
    assertFalse(session.pipeline().metrics().running());
}
```

- [ ] **Step 2: Run the session test and verify failure.**

```powershell
.\gradlew.bat :desktop-app:test --tests "*AudioSessionTest" --rerun-tasks
```

- [ ] **Step 3: Implement all state mutation in one transition function.**

Each public event validates its source state and dispatches an explicit
`SessionEvent`. A validation failure transitions to `FAILED`, stores the exact
reason, stops the pipeline, and throws `SessionException`. `CLOSED` and
`FAILED` remain terminal and repeated cleanup is harmless.

- [ ] **Step 4: Run session and audio tests together.**

```powershell
.\gradlew.bat :desktop-app:test --tests "io.audiobridge.desktop.session.*" --tests "io.audiobridge.desktop.audio.*" --rerun-tasks
```

---

### Task 5: SessionManager and Netty Routing

**Interfaces:**

```java
AudioSession open(Channel channel);
void route(ChannelId channelId, Packet packet);
void channelInactive(ChannelId channelId);
void fail(ChannelId channelId, Throwable cause);
Optional<AudioSession> find(ChannelId channelId);
int size();
void closeAll();
```

- [ ] **Step 1: Write failing manager and handler integration tests.**

Capture the created session from `find(channel.id())`, then verify handshake and
audio routing, heartbeat activity, ignored valid control, pre-handshake audio
closure, incompatible/repeated handshake closure, exception failure, inactive
removal/resource release, and idempotent `closeAll`.

```java
@Test
void channelLifecycleCreatesRoutesAndRemovesSession() {
    SessionManager manager = new SessionManager();
    EmbeddedChannel channel = new EmbeddedChannel(new AudioChannelHandler(manager));
    AudioSession session = manager.find(channel.id()).orElseThrow();
    channel.writeInbound(handshake(48000, 2, 16));
    assertEquals(SessionState.READY, session.state());
    channel.writeInbound(audio(48000, 2, new byte[4]));
    assertEquals(SessionState.STREAMING, session.state());
    channel.close();
    channel.runPendingTasks();
    assertEquals(SessionState.CLOSED, session.state());
    assertEquals(0, manager.size());
}
```

- [ ] **Step 2: Run manager/handler tests and verify failure.**

```powershell
.\gradlew.bat :desktop-app:test --tests "io.audiobridge.desktop.session.*" --tests "io.audiobridge.desktop.handler.*" --rerun-tasks
```

- [ ] **Step 3: Implement `ChannelId -> AudioSession` ownership.**

The manager entry stores both the Netty `Channel` and Netty-independent
`AudioSession`. Use `ConcurrentHashMap.putIfAbsent`; route by concrete packet
type. Legal unsupported controls are ignored by the session only in
`READY/STREAMING`.

- [ ] **Step 4: Make `AudioChannelHandler` a router.**

Remove UUID state and per-packet logging. `channelActive` opens a session,
`channelRead0` delegates to `route`, `channelInactive` removes/cleans it, and
`exceptionCaught` marks failure then closes the channel. A `SessionException`
from routing logs its reason and closes the channel without blocking.

- [ ] **Step 5: Run the whole Desktop suite.**

```powershell
.\gradlew.bat :desktop-app:test --rerun-tasks
```

---

### Task 6: Documentation Synchronization

**Files:**

- `docs/04-desktop/05-AudioSessionAndBufferDesign.md`
- `docs/02-architecture/03-ThreadModel.md`
- `docs/02-architecture/05-AudioPipeline.md`
- `docs/02-architecture/06-StateMachine.md`
- `docs/04-desktop/03-DesktopClassDesign.md`
- `docs/00-project/01-CurrentStatus.md`

- [ ] **Step 1: Correct the thread and pipeline documents.**

State that `PacketDecoder` runs on the Netty EventLoop, and that the bounded
SPSC PCM ring—not a universal `BlockingQueue`—bridges network and renderer.
List only the currently accepted 48000 Hz / two-channel / signed 16-bit
little-endian format.

- [ ] **Step 2: Correct state and class design documents.**

Document all seven states, explicit events, terminal cleanup, immutable format
and metrics, `tryLock` contention behavior, and `ChannelId` ownership.

- [ ] **Step 3: Update CurrentStatus from actual implementation and results.**

Record implemented behavior, exclusions, exact test totals/commands, remaining
risks, and next work. Explicitly say the no-response handshake is temporary,
Wire v1 is not frozen, Android requires a distinct response design first, and
the six-byte request payload must never be reused as a response.

- [ ] **Step 4: Review the documentation diff.**

```powershell
git diff -- docs/00-project docs/02-architecture docs/04-desktop
```

Expected: no claim that JavaFX, WASAPI, Android, Discovery, handshake ACK, or
multiple PCM formats are implemented.

---

### Task 7: Full Verification and Handoff

- [ ] **Step 1: Run the required full build.**

```powershell
.\gradlew.bat clean build --rerun-tasks
```

- [ ] **Step 2: Run protocol regression tests independently.**

```powershell
.\gradlew.bat :protocol:test --rerun-tasks
```

- [ ] **Step 3: Run Desktop tests independently.**

```powershell
.\gradlew.bat :desktop-app:test --rerun-tasks
```

- [ ] **Step 4: Count JUnit XML results and inspect scope.**

```powershell
Get-ChildItem protocol\build\test-results,desktop-app\build\test-results -Recurse -Filter 'TEST-*.xml'
git status --short --branch
git diff --check
```

Expected: all commands report `BUILD SUCCESSFUL`, JUnit has zero failures and
errors, only requested files are changed, and changes remain uncommitted.

- [ ] **Step 5: Report the handoff.**

Report modified files, state-machine design, ring-buffer concurrency policy,
test totals/results, exact commands, known risks, and next-stage advice. Do not
commit, push, merge, or create a pull request.
