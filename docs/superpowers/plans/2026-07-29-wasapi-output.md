# WASAPI Output Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the production Desktop discard sink with a Windows 10+ shared-mode, event-driven WASAPI renderer that delays handshake acceptance until the native stream is running and cleans every Session/native resource deterministically.

**Architecture:** Keep the existing bounded `AudioPipeline` and one-Renderer-per-Session ownership. Extract the platform-independent PCM fill policy, make Renderer startup asynchronous, and add a dedicated `WasapiAudioRenderer` whose thread exclusively owns COM, `IAudioClient3`, `IAudioRenderClient`, MMCSS registration, and endpoint events. Native bindings remain behind a fakeable `WasapiStream` boundary; normal tests never require an audio device.

**Tech Stack:** Java 21, Gradle 8.14, JUnit 5.10.2, JNA/JNA Platform 5.19.1, Windows 10+ Core Audio/WASAPI, Netty 4.1.108.Final

## Global Constraints

- Work only on `feature/wasapi-output`, based on merged `develop` commit `4fc1ac7`.
- Desktop runtime minimum is Windows 10; Java runtime remains Java 21.
- Add only `net.java.dev.jna:jna-platform:5.19.1`; do not add JavaFX or another audio library.
- Production uses the default `eRender` / `eMultimedia` endpoint only.
- Use `IAudioClient3` shared mode with `AUDCLNT_STREAMFLAGS_EVENTCALLBACK` and the reported default engine period.
- The only PCM format is 48000 Hz, stereo, signed 16-bit little-endian, four bytes per sample frame; do not add resampling or format conversion.
- Do not change any Wire type, field, status value, payload length, golden vector, or Protocol version.
- Send handshake `ACCEPTED` only after the native stream is running; native startup failure maps to `SERVER_ERROR`.
- All Session state completion transitions execute on the owning Netty EventLoop; EventLoop code must never wait, join, call an audio device, or release COM objects.
- `GetBuffer` and its matching `ReleaseBuffer` must occur on the same Renderer thread and in strict alternating order.
- Normal render-event processing must not allocate a temporary PCM array, log, format strings, or wait for Pipeline data.
- `stop()` remains idempotent and non-waiting; Channel inactivity during negotiation must make native completion stale and produce no response.
- Device invalidation or runtime native failure fails the Session and closes the Channel; do not auto-switch, retry, or reconnect in M8.
- Normal `test` must be device-independent and silent; real endpoint/tone validation belongs to an opt-in Windows task.
- Do not implement Android, JavaFX, UDP Discovery, DISCONNECT, heartbeat timeout/ACK, reconnect, exclusive mode, device selection, or volume UI.
- Write each production behavior through a visible RED/GREEN test cycle and commit each task independently.
- Final validation must run all repository-required Gradle commands with `--rerun-tasks`, the opt-in WASAPI task, and `git diff --check`.

## File Map

Create shared Renderer policy files:

- `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/RendererBackend.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/PcmBufferFiller.java`

Create asynchronous handshake files:

- `desktop-app/src/main/java/io/audiobridge/desktop/session/HandshakeProgress.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/session/PendingHandshake.java`

Create WASAPI boundary and binding files:

- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/WasapiRendererConfig.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/WasapiStream.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/WasapiStreamFactory.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/WasapiStreamInfo.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/WasapiWaitResult.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/WasapiException.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/WasapiConstants.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/WasapiGuids.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/WaveFormatEx.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/ComObject.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/MmDeviceEnumerator.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/MmDevice.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/AudioClient3.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/AudioRenderClient.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/AvrtLibrary.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/NativeResourceStack.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/ComApartment.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/WinEvent.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/MmcssRegistration.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/JnaWasapiStreamFactory.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/JnaWasapiStream.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/WasapiAudioRenderer.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi/WasapiAudioRendererFactory.java`

Create focused tests under matching packages, plus:

- `desktop-app/src/test/java/io/audiobridge/desktop/audio/wasapi/WaveFormatExTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/audio/wasapi/WasapiBindingContractTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/audio/wasapi/NativeResourceStackTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/audio/wasapi/JnaWasapiStreamIntegrationTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/audio/wasapi/WasapiAudioRendererTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/audio/wasapi/WasapiSessionIntegrationTest.java`

Create documentation:

- `docs/04-desktop/06-WasapiOutputDesign.md`

Modify existing production/test/build/documentation files only where each task lists them.

---

### Task 1: Extract the reusable non-allocating PCM fill policy

**Files:**
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/RendererBackend.java`
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/PcmBufferFiller.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/PcmRenderCycle.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/RendererMetrics.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/SimulatedAudioRenderer.java`
- Modify test: `desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer/SimulatedAudioRendererCycleTest.java`
- Modify test: `desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer/SimulatedAudioRendererLifecycleTest.java`
- Modify test: `desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer/ControllableAudioRenderer.java`
- Test: `desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer/PcmBufferFillerTest.java`

**Interfaces:**
- Produces: `enum RendererBackend { SIMULATED, WASAPI }`
- Produces: public final `PcmBufferFiller(AudioPipeline pipeline, int prebufferFrames, boolean rebufferOnUnderflow)` with narrowly scoped public Renderer operations
- Produces: `int prepare(byte[] destination, int offset, int length)`, `void commit(int length, int readBytes)`, `void fail(Throwable)`, lifecycle and metric accessors
- Changes: `RendererMetrics` gains `RendererBackend backend`, `int enginePeriodFrames`, and `int endpointBufferFrames`
- Guarantees: `prepare/commit` do not allocate, accept only sample-frame-aligned ranges, and permit at most one prepared range at a time

- [ ] **Step 1: Add failing filler tests**

Create `PcmBufferFillerTest` with concrete tests for prebuffer silence, variable
request sizes, full reads, short-read suffix zeroing, stable rebuffering,
alignment rejection, commit-without-prepare, double-prepare rejection, failure
state, metrics, and reuse of the same destination array. Core test shape:

```java
@Test
void shortReadZeroFillsSuffixAndReentersPrebufferingAfterCommit() {
    AudioPipeline pipeline = new AudioPipeline(PcmAudioFormat.DESKTOP_PCM, 19_200);
    pipeline.start();
    pipeline.accept(audio(patternedPcm(8)));
    PcmBufferFiller filler = new PcmBufferFiller(pipeline, 2, true);
    byte[] destination = new byte[12];

    filler.begin();
    int read = filler.prepare(destination, 0, 12);
    filler.commit(12, read);

    assertAll(
            () -> assertEquals(8, read),
            () -> assertArrayEquals(
                    new byte[] {1,2,3,4,5,6,7,8,0,0,0,0},
                    destination
            ),
            () -> assertEquals(RendererState.PREBUFFERING, filler.state()),
            () -> assertEquals(1, filler.underflowCount()),
            () -> assertEquals(4, filler.silenceBytes())
    );
}
```

- [ ] **Step 2: Run the focused tests and capture RED**

```powershell
.\gradlew.bat :desktop-app:test --tests "*PcmBufferFillerTest" --rerun-tasks
```

Expected: test compilation fails because `PcmBufferFiller` and
`RendererBackend` do not exist and `RendererMetrics` lacks backend/device
fields.

- [ ] **Step 3: Implement `PcmBufferFiller` and backend metrics**

Use a primitive pending-state flag, never a per-cycle result record:

```java
int prepare(byte[] destination, int offset, int length) {
    validateAlignedRange(destination, offset, length);
    if(fillPending) {
        throw new IllegalStateException("Previous PCM fill has not been committed");
    }
    boolean consume = state == RendererState.RUNNING
            || pipeline.bufferedBytes() >= prebufferBytes;
    int readBytes = consume ? pipeline.read(destination, offset, length) : 0;
    Arrays.fill(destination, offset + readBytes, offset + length, (byte) 0);
    pendingConsumedPipeline = consume;
    fillPending = true;
    if(consume) {
        state = RendererState.RUNNING;
    }
    return readBytes;
}
```

`commit` updates all counters only after the caller successfully transfers the
prepared range to its output. `fail` clears any pending fill, records the first
failure string, and enters `FAILED`.

- [ ] **Step 4: Delegate the simulated cycle to the filler**

Keep the existing fixed `periodBuffer`. `renderPeriod()` must call
`prepare -> output.write -> commit`, and call `filler.fail(failure)` before
rethrowing an output failure. Populate simulated metrics with:

```java
RendererBackend.SIMULATED,
config.periodFrames(),
config.periodFrames()
```

No current timing, lifecycle, array-reuse, or extended-profile behavior may
change.

- [ ] **Step 5: Run focused and regression tests**

```powershell
.\gradlew.bat :desktop-app:test --tests "*PcmBufferFillerTest" --tests "*SimulatedAudioRenderer*" --tests "*RendererConfigTest" --rerun-tasks
```

Expected: all selected tests pass with no warnings or leaked threads.

- [ ] **Step 6: Commit the shared policy**

```powershell
git add desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer desktop-app/src/test/java/io/audiobridge/desktop/audio/renderer
git commit -m "refactor(desktop): share PCM fill policy"
```

---

### Task 2: Make handshake acceptance await Renderer readiness

**Files:**
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/session/HandshakeProgress.java`
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/session/PendingHandshake.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/AudioRenderer.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/audio/renderer/SimulatedAudioRenderer.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/session/HandshakeDecision.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/session/AudioSession.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/session/SessionManager.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/session/SessionRouteResult.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/handler/AudioChannelHandler.java`
- Modify tests: `ControllableAudioRenderer.java`, `AudioSessionTest.java`, `SessionManagerTest.java`, `AudioChannelHandlerTest.java`

**Interfaces:**
- Changes: `AudioRenderer.start()` returns the shared `CompletableFuture<Void>` readiness future
- Produces: sealed `HandshakeProgress`, implemented by existing `HandshakeDecision` and new `PendingHandshake`
- Produces: `PendingHandshake(long requestSequence, CompletableFuture<Void> readiness)`
- Changes: `AudioSession.onHandshake(HandshakePacket)` returns `HandshakeProgress`
- Produces: `Optional<HandshakeDecision> AudioSession.completeHandshake(long requestSequence, Throwable failure)`
- Produces: corresponding `SessionManager.completeHandshake(ChannelId, long, Throwable)`
- Changes: `SessionRouteResult` can contain an immediate decision or a pending handshake while preserving the singleton no-response result

- [ ] **Step 1: Add failing asynchronous Session and Handler tests**

Add tests proving:

```java
@Test
void acceptedResponseWaitsForRendererReadiness() {
    ControllableAudioRenderer renderer = new ControllableAudioRenderer();
    EmbeddedChannel channel = channel(renderer);

    channel.writeInbound(handshake(41));
    assertNull(channel.readOutbound());
    assertEquals(SessionState.NEGOTIATING, session(channel).state());

    renderer.completeStart();
    channel.runPendingTasks();

    HandshakeResponsePacket response = assertInstanceOf(
            HandshakeResponsePacket.class,
            channel.readOutbound()
    );
    assertEquals(HandshakeResponseStatus.ACCEPTED, response.status());
    assertTrue(channel.isOpen());
}
```

Also cover startup failure -> `SERVER_ERROR` then close-after-write, duplicate
handshake while pending -> `INVALID_STATE`, AUDIO while pending -> protocol
failure, Channel close before readiness -> no response, stale request sequence,
callback executing first on a non-EventLoop thread, scheduling rejection, and
`SessionRouteResult.noResponse()` identity after the change.

- [ ] **Step 2: Run focused tests and capture RED**

```powershell
.\gradlew.bat :desktop-app:test --tests "*AudioSessionTest" --tests "*SessionManagerTest" --tests "*AudioChannelHandlerTest" --rerun-tasks
```

Expected: compilation fails on the new readiness API and pending result types.

- [ ] **Step 3: Implement the shared Renderer start future**

`SimulatedAudioRenderer.start()` must return one future and complete it after
`Thread.start()` succeeds. A synchronous thread-start failure completes start
exceptionally, marks failure, releases termination, and is not reported twice.
Update `ControllableAudioRenderer` with:

```java
private final CompletableFuture<Void> start = new CompletableFuture<>();

@Override
public CompletableFuture<Void> start() {
    startCount.incrementAndGet();
    return start;
}

public void completeStart() { start.complete(null); }
public void failStart(Throwable failure) { start.completeExceptionally(failure); }
```

Fixtures that represent immediate simulated readiness call `completeStart()`
before handshake.

- [ ] **Step 4: Implement pending Session completion**

`HandshakeDecision` implements `HandshakeProgress`. `PendingHandshake` also
implements it and rejects a null future. On a legal handshake, `AudioSession`
enters `NEGOTIATING`, starts Pipeline, calls Renderer start, records the request
sequence, and returns `PendingHandshake`. It does not enter `READY` yet.

```java
public synchronized Optional<HandshakeDecision> completeHandshake(
        long requestSequence,
        Throwable failure
) {
    if(state != SessionState.NEGOTIATING
            || pendingHandshakeSequence != requestSequence) {
        return Optional.empty();
    }
    pendingHandshakeSequence = NO_PENDING_HANDSHAKE;
    if(failure != null) {
        failPipeline("Failed to start audio renderer", unwrap(failure));
        return Optional.of(new HandshakeDecision(
                requestSequence,
                HandshakeResponseStatus.SERVER_ERROR
        ));
    }
    transition(SessionEvent.HANDSHAKE_ACCEPTED);
    return Optional.of(new HandshakeDecision(
            requestSequence,
            HandshakeResponseStatus.ACCEPTED
    ));
}
```

Immediate format/state rejections remain `HandshakeDecision` values.

- [ ] **Step 5: Route and observe pending completion on the EventLoop**

The handler attaches `whenComplete` without blocking, then always submits the
completion back to `ctx.executor()` before touching Session state or writing a
response. If the Session is gone or completion is stale, do nothing. Reuse the
existing response-writing method so accepted/rejected close ordering and
outbound sequence behavior remain unchanged.

Handle a rejected EventLoop submission by failing SessionManager and closing
the Channel; never execute a Session completion directly on the native thread.

- [ ] **Step 6: Run focused and full Desktop tests**

```powershell
.\gradlew.bat :desktop-app:test --tests "*AudioSessionTest" --tests "*SessionManagerTest" --tests "*AudioChannelHandlerTest" --tests "*SimulatedAudioRenderer*" --rerun-tasks
.\gradlew.bat :desktop-app:test --rerun-tasks
```

Expected: all tests pass; no response is emitted before readiness and no
EventLoop is blocked.

- [ ] **Step 7: Commit asynchronous readiness**

```powershell
git add desktop-app/src/main/java/io/audiobridge/desktop desktop-app/src/test/java/io/audiobridge/desktop
git commit -m "feat(desktop): await renderer handshake readiness"
```

---

### Task 3: Add JNA dependency and Core Audio binding contracts

**Files:**
- Modify: `desktop-app/build.gradle`
- Create: WASAPI files `WasapiRendererConfig.java`, `WasapiStream.java`, `WasapiStreamFactory.java`, `WasapiStreamInfo.java`, `WasapiWaitResult.java`, `WasapiException.java`, `WasapiConstants.java`, `WasapiGuids.java`, `WaveFormatEx.java`, `ComObject.java`, `MmDeviceEnumerator.java`, `MmDevice.java`, `AudioClient3.java`, `AudioRenderClient.java`, `AvrtLibrary.java`
- Test: `WaveFormatExTest.java`
- Test: `WasapiBindingContractTest.java`

**Interfaces:**
- Adds: `implementation "net.java.dev.jna:jna-platform:5.19.1"`
- Produces: `WasapiRendererConfig.stableDefault()` with target 480 frames, prebuffer 2880 frames, and stable rebuffering
- Produces: fakeable `WasapiStreamFactory.open(PcmAudioFormat, WasapiRendererConfig)` and thread-confined `WasapiStream`
- Produces: fixed-format `WaveFormatEx.desktopPcm()` with native size 18
- Produces: explicit GUIDs, constants, HRESULT exception, and COM wrappers

- [ ] **Step 1: Add the dependency and failing binding tests**

Use exact structure assertions:

```java
@Test
void desktopWaveFormatHasExactNativeLayoutAndValues() {
    WaveFormatEx format = WaveFormatEx.desktopPcm();
    format.write();

    assertAll(
            () -> assertEquals(18, format.size()),
            () -> assertEquals(1, Short.toUnsignedInt(format.wFormatTag)),
            () -> assertEquals(2, Short.toUnsignedInt(format.nChannels)),
            () -> assertEquals(48_000, format.nSamplesPerSec),
            () -> assertEquals(192_000, format.nAvgBytesPerSec),
            () -> assertEquals(4, Short.toUnsignedInt(format.nBlockAlign)),
            () -> assertEquals(16, Short.toUnsignedInt(format.wBitsPerSample)),
            () -> assertEquals(0, Short.toUnsignedInt(format.cbSize))
    );
}
```

`WasapiBindingContractTest` asserts every constant and vtable slot listed in
Step 3, all GUID strings, default config, frame/byte overflow checks, and
`WasapiException` hexadecimal HRESULT formatting.

- [ ] **Step 2: Run tests and capture RED**

```powershell
.\gradlew.bat :desktop-app:test --tests "*WaveFormatExTest" --tests "*WasapiBindingContractTest" --rerun-tasks
```

Expected: compilation fails because binding/config types do not exist.

- [ ] **Step 3: Implement exact constants and structures**

Use these binding values:

```text
AUDCLNT_SHAREMODE_SHARED = 0
AUDCLNT_STREAMFLAGS_EVENTCALLBACK = 0x00040000
AUDCLNT_BUFFERFLAGS_SILENT = 0x00000002
eRender = 0
eMultimedia = 1
CLSCTX_ALL = 0x17
COINIT_MULTITHREADED = 0x0

IMMDeviceEnumerator.GetDefaultAudioEndpoint slot = 4
IMMDevice.Activate slot = 3
IAudioClient.GetBufferSize slot = 4
IAudioClient.GetCurrentPadding slot = 6
IAudioClient.Start slot = 10
IAudioClient.Stop slot = 11
IAudioClient.SetEventHandle slot = 13
IAudioClient.GetService slot = 14
IAudioClient3.GetSharedModeEnginePeriod slot = 18
IAudioClient3.InitializeSharedAudioStream slot = 20
IAudioRenderClient.GetBuffer slot = 3
IAudioRenderClient.ReleaseBuffer slot = 4
```

`WaveFormatEx` uses `@FieldOrder`, primitive-width-compatible fields, and
`ALIGN_NONE` so `size()` is exactly 18. Construct GUIDs from the canonical
Windows SDK strings and keep raw COM wrappers package-private.

- [ ] **Step 4: Implement the fakeable stream contract**

```java
interface WasapiStream extends AutoCloseable {
    WasapiStreamInfo info();
    void primeSilence();
    void start();
    WasapiWaitResult awaitEvent();
    int writableFrames();
    void write(byte[] pcm, int offset, int frames, boolean entirelySilent);
    void stop();
    void signalStop();
    @Override void close();
}
```

Document that only `signalStop` is cross-thread; all other methods are called
from the owning Renderer thread. Validate `WasapiStreamInfo` and config fields
as positive and frame-safe.

- [ ] **Step 5: Run binding tests and dependency reporting**

```powershell
.\gradlew.bat :desktop-app:test --tests "*WaveFormatExTest" --tests "*WasapiBindingContractTest" --rerun-tasks
.\gradlew.bat :desktop-app:dependencies --configuration runtimeClasspath
```

Expected: tests pass and runtime classpath contains matching JNA/JNA Platform
5.19.1 only once.

- [ ] **Step 6: Commit binding contracts**

```powershell
git add desktop-app/build.gradle desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi desktop-app/src/test/java/io/audiobridge/desktop/audio/wasapi
git commit -m "feat(desktop): add WASAPI JNA binding contracts"
```

---

### Task 4: Implement the JNA WASAPI stream and native resource lifecycle

**Files:**
- Create: `NativeResourceStack.java`, `ComApartment.java`, `WinEvent.java`, `MmcssRegistration.java`, `JnaWasapiStreamFactory.java`, `JnaWasapiStream.java`
- Test: `NativeResourceStackTest.java`
- Test: `JnaWasapiStreamIntegrationTest.java`
- Modify: `desktop-app/build.gradle`

**Interfaces:**
- Produces: `JnaWasapiStreamFactory implements WasapiStreamFactory`
- Produces: package-private resource wrappers whose `close()` is idempotent
- Produces: Gradle `wasapiIntegrationTest` task including tag `windowsNative`, excluded from normal `test`
- Guarantees: reverse cleanup, same-thread GetBuffer/ReleaseBuffer, no per-write temporary array, and cross-thread stop signal safety

- [ ] **Step 1: Add failing resource-stack and integration tests**

`NativeResourceStackTest` uses named fake resources and asserts reverse order,
continued cleanup after failure, suppression order, and repeated close:

```java
@Test
void closesInReverseOrderAndSuppressesLaterFailures() {
    List<String> closed = new ArrayList<>();
    NativeResourceStack resources = new NativeResourceStack();
    resources.push(resource("enumerator", closed, null));
    resources.push(resource("device", closed, new IllegalStateException("device")));
    resources.push(resource("client", closed, new IllegalStateException("client")));

    RuntimeException failure = assertThrows(RuntimeException.class, resources::close);

    assertEquals(List.of("client", "device", "enumerator"), closed);
    assertEquals("client", failure.getMessage());
    assertEquals("device", failure.getSuppressed()[0].getMessage());
    resources.close();
}
```

The tagged integration test initially references `JnaWasapiStreamFactory` and
fails compilation. It must be bounded by JUnit timeout and skip with an explicit
assumption only when not Windows or when no default render endpoint exists.

- [ ] **Step 2: Run unit RED without invoking a device**

```powershell
.\gradlew.bat :desktop-app:test --tests "*NativeResourceStackTest" --rerun-tasks
```

Expected: compilation fails on missing lifecycle classes.

- [ ] **Step 3: Implement idempotent native resource wrappers**

- `ComApartment.open()` accepts `S_OK` and `S_FALSE`, records whether
  `CoUninitialize` is owed, and closes on the same thread.
- `WinEvent` wraps `CreateEventW`, validates non-null handle, provides bounded
  `signal`, and closes once.
- `MmcssRegistration.open("Audio")` wraps
  `AvSetMmThreadCharacteristicsW` and reverts once on the same thread.
- `NativeResourceStack` is LIFO, idempotent, and preserves the first close
  failure with later failures suppressed.

- [ ] **Step 4: Implement `JnaWasapiStreamFactory.open`**

Follow the exact acquisition sequence from the design. On any exception, close
the partial resource stack before rethrowing. Query
`GetSharedModeEnginePeriod` for `WaveFormatEx.desktopPcm()` and select
`defaultPeriodFrames`. Initialize only with EVENTCALLBACK, register the render
event, and obtain buffer size and render service. Preserve the checked
`bufferFrames * 4` arithmetic. After `open()` returns, the renderer allocates
its sole endpoint-sized PCM fill array; the stream does not retain a second PCM
array.

Reject unsupported format, null COM pointers, invalid period ranges, a buffer
smaller than one period, or any failed HRESULT with `WasapiException` carrying
operation and hexadecimal code.

- [ ] **Step 5: Implement strict event/write lifecycle**

`primeSilence()` obtains the full endpoint buffer and releases it with
`AUDCLNT_BUFFERFLAGS_SILENT`. `writableFrames()` returns
`bufferFrames - currentPadding` after validating `0 <= padding <= buffer`.

```java
public void write(byte[] pcm, int offset, int frames, boolean entirelySilent) {
    int bytes = Math.multiplyExact(frames, FRAME_SIZE_BYTES);
    validateArrayRange(pcm, offset, bytes);
    Pointer nativeBuffer = renderClient.getBuffer(frames);
    Throwable primary = null;
    try {
        if(!entirelySilent) {
            nativeBuffer.write(0, pcm, offset, bytes);
        }
    } catch(Throwable failure) {
        primary = failure;
        throw failure;
    } finally {
        try {
            renderClient.releaseBuffer(
                    frames,
                    entirelySilent ? AUDCLNT_BUFFERFLAGS_SILENT : 0
            );
        } catch(Throwable releaseFailure) {
            if(primary != null) primary.addSuppressed(releaseFailure);
            else throw releaseFailure;
        }
    }
}
```

Track the owning Java thread and reject every method except `signalStop` when
called from another thread. Protect stop-handle publication/removal and
`SetEvent` with one short monitor to prevent use-after-close.

- [ ] **Step 6: Register the opt-in native task**

Configure normal `test` to exclude `windowsNative`. Register a separate Test
task with `includeTags "windowsNative"`, one fork, and standard output enabled.
Do not make normal `build` depend on the native task.

- [ ] **Step 7: Run unit and native stream validation**

```powershell
.\gradlew.bat :desktop-app:test --tests "*NativeResourceStackTest" --tests "*WasapiBindingContractTest" --rerun-tasks
.\gradlew.bat :desktop-app:wasapiIntegrationTest --tests "*JnaWasapiStreamIntegrationTest" --rerun-tasks
```

Expected: unit tests pass; on this Windows development machine the native test
opens the default endpoint, primes bounded silence, starts, receives events,
stops, and releases all resources within its timeout. If the machine has no
render endpoint, report the exact HRESULT/environmental blocker; do not weaken
normal tests.

- [ ] **Step 8: Commit the native stream**

```powershell
git add desktop-app/build.gradle desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi desktop-app/src/test/java/io/audiobridge/desktop/audio/wasapi
git commit -m "feat(desktop): implement WASAPI native stream"
```

---

### Task 5: Implement the event-driven WASAPI AudioRenderer

**Files:**
- Create: `WasapiAudioRenderer.java`
- Create: `WasapiAudioRendererFactory.java`
- Test: `WasapiAudioRendererTest.java`
- Modify: `RendererMetrics.java` only if Task 1 review required a compatible accessor adjustment

**Interfaces:**
- Produces: `WasapiAudioRenderer implements AudioRenderer`
- Produces: `WasapiAudioRendererFactory implements AudioRendererFactory`
- Consumes: shared `PcmBufferFiller`, async Renderer start contract, `WasapiStreamFactory`, and WASAPI config
- Guarantees: native-event cadence, no project-created per-cycle PCM/call-container allocation, a quantified supported-public-JNA residual, one startup result, one runtime failure notification, and bounded asynchronous stop

- [ ] **Step 1: Create a strict fake stream and failing Renderer tests**

The fake owns blocking queues/latches, records method calls and byte copies,
and never sleeps. Tests cover:

```java
@Test
void startCompletesOnlyAfterNativeStreamStarts() throws Exception {
    FakeWasapiStream stream = new FakeWasapiStream(info(480, 960));
    stream.blockBeforeStart();
    WasapiAudioRenderer renderer = renderer(stream);

    CompletableFuture<Void> readiness = renderer.start();
    assertFalse(readiness.isDone());

    stream.allowStart();
    assertDoesNotThrow(() -> readiness.get(2, TimeUnit.SECONDS));
    assertEquals(RendererState.PREBUFFERING, renderer.metrics().state());
}
```

Add event data integrity, prebuffer silence flag, partial underflow copy,
variable availability, zero availability, repeated 100000+ frames, stop before
open/during start/while waiting, repeated start/stop, initialization failure,
runtime device invalidation, wait failure, failure-listener throw, cleanup
failure suppression, and no surviving named thread. Use bounded futures/latches
and no timing sleeps.

- [ ] **Step 2: Run Renderer tests and capture RED**

```powershell
.\gradlew.bat :desktop-app:test --tests "*WasapiAudioRendererTest" --rerun-tasks
```

Expected: compilation fails because the WASAPI Renderer/factory do not exist.

- [ ] **Step 3: Implement startup and event loop**

The thread name is `audiobridge-wasapi-<sessionId>`. On the Renderer thread:

```java
try (WasapiStream stream = streamFactory.open(format, config)) {
    publishStream(stream);
    if(stopRequested) return;
    stream.primeSilence();
    stream.start();
    startedAtNanos = System.nanoTime();
    readiness.complete(null);

    while(!stopRequested) {
        if(stream.awaitEvent() == WasapiWaitResult.STOP) break;
        int writableFrames = stream.writableFrames();
        if(writableFrames == 0) continue;
        int length = Math.multiplyExact(writableFrames, format.frameSizeBytes());
        int read = filler.prepare(scratch, 0, length);
        stream.write(scratch, 0, writableFrames, read == 0);
        filler.commit(length, read);
    }
    stream.stop();
}
```

The actual code must guarantee cleanup in `finally`, handle a failure between
`prepare` and `commit` with `filler.fail`, and remove the published stream
before its stop handle can close.

- [ ] **Step 4: Implement startup/runtime failure separation and metrics**

Before readiness succeeds, complete it exceptionally and do not call the
runtime failure listener. After readiness succeeds, mark `FAILED`, call the
listener exactly once, and let SessionManager own Channel cleanup. Listener
failure is suppressed onto the primary native failure.

Populate `RendererBackend.WASAPI`, actual period/buffer frames, zero deadline
metrics, shared filler counters, lifecycle times, thread liveness, and first
failure reason.

- [ ] **Step 5: Run focused Renderer and simulated regressions**

```powershell
.\gradlew.bat :desktop-app:test --tests "*WasapiAudioRendererTest" --tests "*SimulatedAudioRenderer*" --tests "*PcmBufferFillerTest" --rerun-tasks
```

Expected: all selected tests pass and every test Renderer thread terminates.

- [ ] **Step 6: Commit the WASAPI Renderer**

```powershell
git add desktop-app/src/main/java/io/audiobridge/desktop/audio/wasapi desktop-app/src/test/java/io/audiobridge/desktop/audio/wasapi
git commit -m "feat(desktop): add event-driven WASAPI renderer"
```

---

### Task 6: Compose production WASAPI output and validate Session integration

**Files:**
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/application/ApplicationContext.java`
- Modify test: `desktop-app/src/test/java/io/audiobridge/desktop/application/AudioBridgeApplicationTest.java`
- Test: `WasapiSessionIntegrationTest.java`
- Modify: `JnaWasapiStreamIntegrationTest.java`
- Modify tests: `AudioSessionTest.java`, `SessionManagerTest.java`, `AudioChannelHandlerTest.java`, `AudioServerTest.java` only for explicit fake Renderer injection

**Interfaces:**
- Production composition injects `WasapiAudioRendererFactory(new JnaWasapiStreamFactory(), WasapiRendererConfig.stableDefault())`
- Tests inject simulated/controllable/fake factories and never touch a real endpoint
- Native Session integration exercises Pipeline -> filler -> WASAPI with bounded deterministic low-amplitude PCM

- [ ] **Step 1: Add failing composition and Session integration tests**

Add a package-private `ApplicationContext` constructor accepting an
`AudioRendererFactory` and assert the public constructor selects WASAPI while a
test constructor uses a fake. Do not expose native internals from the context.

Add a normal fake-stream Session integration test:

```java
@Test
void handshakeWaitsForWasapiThenAudioReachesNativeStream() throws Exception {
    Fixture fixture = fixtureWithFakeWasapi();
    fixture.channel().writeInbound(handshake(1));
    assertNull(fixture.channel().readOutbound());

    fixture.stream().completeStartup();
    fixture.channel().runPendingTasks();
    assertEquals(
            HandshakeResponseStatus.ACCEPTED,
            response(fixture.channel()).status()
    );

    fixture.channel().writeInbound(audio(patternedPcm(3_840)));
    fixture.stream().signalRender();
    fixture.stream().awaitWrite(Duration.ofSeconds(2));
    assertTrue(fixture.stream().containsRealPcm());
}
```

Also prove native startup failure sends `SERVER_ERROR` then closes, runtime
failure closes an accepted Session, application shutdown waits only at the
outer boundary, and all default-test SessionManager usages inject a fake.

- [ ] **Step 2: Run focused tests and capture RED**

```powershell
.\gradlew.bat :desktop-app:test --tests "*AudioBridgeApplicationTest" --tests "*WasapiSessionIntegrationTest" --tests "*AudioChannelHandlerTest" --tests "*AudioServerTest" --rerun-tasks
```

Expected: composition/integration assertions fail before production wiring.

- [ ] **Step 3: Wire production composition**

Keep native construction at the application root:

```java
AudioRendererFactory rendererFactory = new WasapiAudioRendererFactory(
        new JnaWasapiStreamFactory(),
        WasapiRendererConfig.stableDefault()
);
sessionManager = new SessionManager(rendererFactory);
```

`ApplicationContext.initialize()` creates no device. The device opens only
after a valid handshake. Retain an injectable constructor for tests and reject
null factories.

- [ ] **Step 4: Add bounded native tone Session validation**

Extend the `windowsNative` integration task with a test that starts a real
WASAPI Renderer, feeds a precomputed low-amplitude 440 Hz signed-16 stereo tone
through `AudioPipeline`, runs for a bounded duration, stops, and asserts:

- readiness and termination complete within timeout;
- actual period/buffer frames are positive;
- real PCM bytes and render cycles are nonzero;
- failure reason is null;
- the named WASAPI thread is gone; and
- no temporary PCM array is created per event by the production code.

The tone array is allocated once before the Renderer starts. The test remains
opt-in and may produce audible output.

- [ ] **Step 5: Run normal and native integration tests**

```powershell
.\gradlew.bat :desktop-app:test --rerun-tasks
.\gradlew.bat :desktop-app:wasapiIntegrationTest --rerun-tasks
```

Expected: normal suite is silent/device-independent; native suite plays the
bounded test tone on the current default multimedia endpoint and passes.

- [ ] **Step 6: Commit production composition**

```powershell
git add desktop-app/src/main/java/io/audiobridge/desktop/application desktop-app/src/test/java/io/audiobridge/desktop/application desktop-app/src/test/java/io/audiobridge/desktop/audio/wasapi desktop-app/src/test/java/io/audiobridge/desktop/handler desktop-app/src/test/java/io/audiobridge/desktop/network desktop-app/src/test/java/io/audiobridge/desktop/session
git commit -m "feat(desktop): use WASAPI output in production"
```

---

### Task 7: Synchronize documentation, CurrentStatus, and final validation

**Files:**
- Modify: `README.md`
- Modify: `docs/00-project/01-CurrentStatus.md`
- Modify: `docs/02-architecture/03-ThreadModel.md`
- Modify: `docs/02-architecture/05-AudioPipeline.md`
- Modify: `docs/02-architecture/06-StateMachine.md`
- Modify: `docs/04-desktop/01-DesktopArchitecture.md`
- Modify: `docs/04-desktop/02-DesktopModuleDesign.md`
- Modify: `docs/04-desktop/03-DesktopClassDesign.md`
- Modify: `docs/04-desktop/04-DesktopStartupSequence.md`
- Create: `docs/04-desktop/06-WasapiOutputDesign.md`

**Interfaces:**
- Documents: Windows 10+, JNA 5.19.1, event-driven shared mode, default multimedia endpoint, async handshake readiness, resource/thread ownership, native-test boundary, and exact remaining risks
- Records: actual Gradle commands, XML suite/test totals, actual device period/buffer frames, and native integration result

- [ ] **Step 1: Update current/target architecture wording**

Replace stale claims that JNA/WASAPI are unimplemented. Clearly distinguish:

```text
implemented: default eMultimedia endpoint, shared event-driven IAudioClient3,
             48000/2/16, async handshake readiness, fail-and-close invalidation
deferred:    picker, hot switch, retry, exclusive mode, resampler, JavaFX,
             Android, final latency tuning
```

Document that `PcmOutput` is simulation-only and that production uses a
dedicated WASAPI Renderer. Document the exact COM/event/MMCSS acquisition and
release order, EventLoop callback handoff, startup/runtime failure distinction,
and the fact that the current 60 ms prebuffer prevents a sub-50 ms claim.

- [ ] **Step 2: Run documentation consistency searches**

```powershell
Select-String -Path README.md,docs\00-project\*.md,docs\02-architecture\*.md,docs\04-desktop\*.md -Pattern "WASAPI.*not implemented|future WASAPI|DiscardingPcmOutput.*current|Windows 7|Windows 8"
Select-String -Path docs\**\*.md -Pattern "exclusive mode|device switching|resampler" -Context 1,1
git diff --check
```

Expected: no current-status document says WASAPI is absent; target-only text is
explicitly labeled; deferred features are not claimed implemented.

- [ ] **Step 3: Run fresh required validation**

```powershell
.\gradlew.bat clean build --rerun-tasks
.\gradlew.bat :protocol:test --rerun-tasks
.\gradlew.bat :desktop-app:test --rerun-tasks
.\gradlew.bat :desktop-app:wasapiIntegrationTest --rerun-tasks
.\gradlew.bat :desktop-app:desktopExtendedTest -Daudiobridge.extendedDurationMinutes=1 --rerun-tasks
git diff --check
git status --short --branch
```

Expected: all commands exit zero; normal tests are silent and native task is
bounded. Read every `TEST-*.xml` suite attribute to report literal tests,
failures, errors, and skipped counts. Record the real endpoint engine period
and buffer frames printed by the native task.

- [ ] **Step 4: Perform process/thread/resource checks**

Run the headless Desktop server on a temporary port, complete a controlled
fake/native Session as appropriate, stop it, and verify no process remains.
Within tests, assert no `audiobridge-wasapi-*` or `audiobridge-render-*` test
thread survives termination. Report that COM/interface/handle cleanup is
supported by unit/native evidence; do not claim OS-wide leak proof.

- [ ] **Step 5: Update CurrentStatus with literal evidence and risks**

Include implemented behavior, corrected branch/milestone, commands, exact test
counts, native device result, current runnable state, unimplemented features,
known risks, and next recommendation. The next recommendation is Android
capture/transport followed by measured buffer/latency tuning, not JavaFX.

- [ ] **Step 6: Commit synchronized documentation**

```powershell
git add README.md docs/00-project/01-CurrentStatus.md docs/02-architecture docs/04-desktop
git commit -m "docs(desktop): document WASAPI output status"
```

- [ ] **Step 7: Final branch audit**

```powershell
git diff --stat 4fc1ac7...HEAD
git diff --check 4fc1ac7...HEAD
git log --oneline 4fc1ac7..HEAD
git status --short --branch
```

Expected: only M8 design/plan, Renderer/session/native implementation, tests,
build dependency/task, and synchronized docs changed; the worktree is clean;
nothing is pushed or merged automatically.
