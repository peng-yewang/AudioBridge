# Android Sender Core Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build the first Android 10+ sender that captures eligible system playback, completes the existing AudioBridge handshake, and streams bounded-latency 48 kHz stereo PCM to the Desktop receiver.

**Architecture:** Split the platform-neutral Wire codec from its Netty adapters, then make the Android application depend only on the neutral protocol module. A MediaProjection foreground service owns an explicit sender state machine, exact-format `AudioRecord`, bounded reusable frame pool, and blocking TCP transport isolated on IO workers; the Compose Activity only requests consent and renders state.

**Tech Stack:** Java 17-compatible shared protocol, Java 21 Desktop, Gradle 8.14, Android Gradle Plugin 8.13.2, Kotlin 2.3.21, Jetpack Compose BOM 2026.06.00, AndroidX Activity 1.13.0, Lifecycle 2.11.0, Coroutines 1.10.2, Netty 4.1.108.Final, JUnit 5 for JVM modules, JUnit 4 plus coroutines-test for Android local tests.

## Global Constraints

- Work only on `feature/android-sender-core`; never modify or merge `main`.
- Do not push during implementation unless the user separately authorizes it.
- Wire Magic stays `0xAB55`, version stays `1`, common header stays 24 bytes, and maximum complete frame stays 65536 bytes.
- Header and metadata integers remain big-endian; PCM remains signed 16-bit little-endian.
- The only accepted format is PCM 48000 Hz, two channels, 16-bit, four bytes per sample frame.
- A normal AUDIO packet contains 3840 PCM bytes, advertises `frameDuration=20` milliseconds, and is 3875 bytes including header and metadata.
- Android sends no AUDIO before a correlated `HANDSHAKE_RESPONSE(ACCEPTED)`.
- Android uses `minSdk 29`, `targetSdk 36`, and `compileSdk 36`.
- Android must not package Netty, JNA, JavaFX, or Desktop classes.
- Capture-to-network buffering has exactly four reusable slots and never grows.
- Steady-state capture/send must not allocate a new PCM `ByteArray` per packet.
- Every stop/failure path closes the socket, stops/releases `AudioRecord`, stops `MediaProjection`, cancels workers, and is idempotent.
- No UDP Discovery, automatic reconnect, resampling, compression, encryption, heartbeat protocol redesign, or DISCONNECT implementation is included.
- Automated success and physical-device end-to-end success must be reported separately.

---

## File Structure

### Shared protocol and Netty adapter

- `protocol/src/main/java/io/audiobridge/protocol/codec/PacketCodec.java`: authoritative `ByteBuffer` encoder and one-frame streaming decoder.
- `protocol/src/main/java/io/audiobridge/protocol/codec/ProtocolCodecException.java`: platform-neutral malformed/encode failure.
- `protocol/src/test/java/io/audiobridge/protocol/codec/PacketCodecTest.java`: pure codec round trips, fragmentation, sticky frames, and validation.
- `protocol/src/test/resources/golden/audio-v1.properties`: literal canonical 20 ms AUDIO frame.
- `protocol-netty/src/main/java/io/audiobridge/protocol/codec/PacketEncoder.java`: thin Netty outbound adapter using `PacketCodec`.
- `protocol-netty/src/main/java/io/audiobridge/protocol/codec/PacketDecoder.java`: thin Netty inbound adapter using `PacketCodec`.
- `protocol-netty/src/test/java/io/audiobridge/protocol/codec/NettyPacketCodecTest.java`: Netty half/sticky/error translation coverage.
- `protocol-netty/build.gradle`: shared protocol plus Netty/JUnit dependencies.

### Android application

- `android-app/build.gradle`: Android/Kotlin/Compose dependencies and SDK configuration.
- `android-app/src/main/AndroidManifest.xml`: Activity, foreground service, capture/network/notification permissions.
- `android-app/src/main/java/io/audiobridge/androidapp/AudioBridgeAndroidApplication.kt`: process-owned state store.
- `android-app/src/main/java/io/audiobridge/androidapp/MainActivity.kt`: validation, consent launcher, service intents.
- `android-app/src/main/java/io/audiobridge/androidapp/ui/SenderScreen.kt`: minimal Compose host/port/start/stop/status UI.
- `android-app/src/main/java/io/audiobridge/androidapp/ui/SenderStatusStore.kt`: immutable `StateFlow` snapshots shared by Activity and service.
- `android-app/src/main/java/io/audiobridge/androidapp/session/SenderState.kt`: state enum.
- `android-app/src/main/java/io/audiobridge/androidapp/session/SenderEvent.kt`: event sealed interface.
- `android-app/src/main/java/io/audiobridge/androidapp/session/SenderStateMachine.kt`: sole transition authority.
- `android-app/src/main/java/io/audiobridge/androidapp/session/SenderSnapshot.kt`: UI-visible immutable state/failure/metrics.
- `android-app/src/main/java/io/audiobridge/androidapp/session/SenderMetrics.kt`: monotonic counters.
- `android-app/src/main/java/io/audiobridge/androidapp/buffer/PcmFrameSlot.kt`: one 3840-byte PCM array and one 3875-byte encoded array.
- `android-app/src/main/java/io/audiobridge/androidapp/buffer/PcmFramePool.kt`: four-slot SPSC ownership queues and metrics.
- `android-app/src/main/java/io/audiobridge/androidapp/network/SenderTransport.kt`: blocking transport contract.
- `android-app/src/main/java/io/audiobridge/androidapp/network/TcpSenderTransport.kt`: socket, handshake, codec, sequence, timestamps.
- `android-app/src/main/java/io/audiobridge/androidapp/network/TransportConfig.kt`: validated host/port/timeouts.
- `android-app/src/main/java/io/audiobridge/androidapp/capture/PlaybackCaptureSource.kt`: exact-format capture contract.
- `android-app/src/main/java/io/audiobridge/androidapp/capture/AudioRecordFacade.kt`: testable boundary around framework recording calls.
- `android-app/src/main/java/io/audiobridge/androidapp/capture/AndroidPlaybackCaptureSource.kt`: framework `AudioPlaybackCapture` adapter.
- `android-app/src/main/java/io/audiobridge/androidapp/session/SenderController.kt`: connect/negotiate/capture/send/cleanup orchestration.
- `android-app/src/main/java/io/audiobridge/androidapp/service/AudioCaptureService.kt`: MediaProjection foreground-service owner.
- `android-app/src/main/java/io/audiobridge/androidapp/service/ServiceCommand.kt`: pure parser for validated START/STOP intents.
- `android-app/src/main/java/io/audiobridge/androidapp/service/ServiceNotification.kt`: notification channel and Stop action.
- `android-app/src/main/res/values/strings.xml`: user-visible text.
- `android-app/src/main/res/values/themes.xml`: minimal Material theme.

Tests mirror these packages under `android-app/src/test/java` and use fakes in the same test file when the fake has only one consumer.

---

### Task 1: Add the platform-neutral Wire codec

**Files:**
- Create: `protocol/src/main/java/io/audiobridge/protocol/codec/PacketCodec.java`
- Create: `protocol/src/main/java/io/audiobridge/protocol/codec/ProtocolCodecException.java`
- Replace: `protocol/src/test/java/io/audiobridge/protocol/codec/PacketCodecTest.java`
- Create: `protocol/src/test/resources/golden/audio-v1.properties`
- Modify: `protocol/build.gradle`

**Interfaces:**
- Consumes: existing `Packet`, `PacketHeader`, `PacketType`, and five implemented packet models.
- Produces: `int PacketCodec.encodedLength(Packet)`, `void PacketCodec.encode(Packet, ByteBuffer)`, and nullable `Packet PacketCodec.decodeNext(ByteBuffer)`.
- Contract: `decodeNext` leaves `source.position()` unchanged when a complete frame is not available and advances it by exactly one frame on success.

- [ ] **Step 1: Write pure-codec failing tests**

Replace the Netty-oriented test with JUnit 5 tests using real `ByteBuffer` instances. Include these concrete cases:

```java
@Test
void waitsForCompleteFrameWithoutConsumingPartialInput() {
    PacketCodec codec = new PacketCodec();
    ByteBuffer complete = ByteBuffer.allocate(39);
    codec.encode(acceptedResponse(11L, 12L, 7L), complete);
    complete.flip();
    complete.limit(23);
    int originalPosition = complete.position();

    assertNull(codec.decodeNext(complete));
    assertEquals(originalPosition, complete.position());
}

@Test
void decodesTwoStickyFramesOneAtATime() {
    PacketCodec codec = new PacketCodec();
    ByteBuffer bytes = ByteBuffer.allocate(48);
    codec.encode(new HeartbeatPacket(1L, 2L), bytes);
    codec.encode(new HeartbeatPacket(3L, 4L), bytes);
    bytes.flip();

    assertEquals(1L, codec.decodeNext(bytes).header().sequence());
    assertEquals(3L, codec.decodeNext(bytes).header().sequence());
    assertFalse(bytes.hasRemaining());
}
```

Also test every packet round trip, every handshake response status, byte-by-byte fragmentation with `compact()/flip()`, wrong Magic/version/type, reserved type, negative/oversized payload, AUDIO metadata shorter than 11, PCM-length mismatch, unknown control/status, header/derived encode-length mismatch, and insufficient destination capacity with position unchanged. Add a fully expanded upper-case HEX property named `canonical20msAudio`. Fix sequence to `2`, timestamp to `3`, payload length to `3851`, sample rate to `48000`, channels to `2`, duration to `20`, and PCM length to `3840`; its PCM bytes are the literal 256-byte sequence from `00` through `FF` repeated exactly 15 times. Do not use a runtime repetition marker in the checked-in golden property.

- [ ] **Step 2: Run the pure tests and verify RED**

Run:

```powershell
.\gradlew.bat :protocol:test --tests io.audiobridge.protocol.codec.PacketCodecTest --rerun-tasks
```

Expected: compilation fails because `PacketCodec` and `ProtocolCodecException` do not exist.

- [ ] **Step 3: Implement the minimal neutral codec**

Expose exactly these three public instance methods on a final `PacketCodec`: `int encodedLength(Packet packet)`, `void encode(Packet packet, ByteBuffer destination)`, and nullable `Packet decodeNext(ByteBuffer source)`. Add this concrete exception:

```java
public final class ProtocolCodecException extends RuntimeException {
    public ProtocolCodecException(String message) { super(message); }
    public ProtocolCodecException(String message, Throwable cause) { super(message, cause); }
}
```

Implement `decodeNext` with a `ByteBuffer duplicate()` for peeking. Validate Magic, version, type, and payload length once 24 bytes are present. Return `null` until `HEADER_SIZE + payloadLength` bytes are available. Parse a limited payload slice, require it to be fully consumed, then advance the original source only after successful construction. For encode, calculate the exact full length first, reject insufficient capacity before the first write, derive payload length independently, and reject a mismatched header declaration. Keep the buffer's existing byte order irrelevant by using a big-endian duplicate/slice internally.

Keep the existing Netty dependency temporarily because the adapters are still physically in this module until Task 2. The new `PacketCodec` itself must import only `java.nio` and AudioBridge packet types.

- [ ] **Step 4: Run pure protocol tests and verify GREEN**

Run:

```powershell
.\gradlew.bat :protocol:test --rerun-tasks
```

Expected: all pure codec and golden-vector tests pass. Existing Netty adapter tests may still run from this module until Task 2.

- [ ] **Step 5: Commit the neutral codec**

```powershell
git add protocol
git commit -m "refactor(protocol): add platform-neutral wire codec"
```

### Task 2: Move Netty adapters into `protocol-netty`

**Files:**
- Create: `protocol-netty/build.gradle`
- Move: `protocol/src/main/java/io/audiobridge/protocol/codec/PacketEncoder.java` to `protocol-netty/src/main/java/io/audiobridge/protocol/codec/PacketEncoder.java`
- Move: `protocol/src/main/java/io/audiobridge/protocol/codec/PacketDecoder.java` to `protocol-netty/src/main/java/io/audiobridge/protocol/codec/PacketDecoder.java`
- Move/replace: Netty-specific validation tests under `protocol-netty/src/test/java/io/audiobridge/protocol/codec/`
- Modify: `settings.gradle`
- Modify: `desktop-app/build.gradle`

**Interfaces:**
- Consumes: Task 1 `PacketCodec` and `ProtocolCodecException`.
- Produces: the unchanged Java names `io.audiobridge.protocol.codec.PacketEncoder` and `PacketDecoder`, now supplied by module `protocol-netty`.
- Desktop source imports remain unchanged.

- [ ] **Step 1: Write adapter equivalence tests before moving production classes**

Create `NettyPacketCodecTest` that encodes a canonical AUDIO packet with `EmbeddedChannel`, independently encodes it with `PacketCodec`, and asserts byte equality. Feed the same bytes to the neutral codec and Netty decoder for field equality. Preserve explicit tests for split header, split payload, two sticky frames, invalid Magic, negative length, malformed fixed payload, and Netty exception translation:

```java
@Test
void adapterBytesEqualNeutralCodecBytes() {
    AudioPacket packet = new AudioPacket(
            2L, 3L, 48_000, (byte) 2, (short) 20, new byte[3_840]
    );
    byte[] neutral = neutralBytes(packet);
    byte[] netty = nettyBytes(packet);
    assertArrayEquals(neutral, netty);
}
```

- [ ] **Step 2: Add the module and verify tests fail before adapters are present**

Add `include(":protocol-netty")`, create the module build file with `api project(":protocol")`, `api "io.netty:netty-all:4.1.108.Final"`, and JUnit 5 test dependencies, then run:

```powershell
.\gradlew.bat :protocol-netty:test --rerun-tasks
```

Expected: compilation fails because the adapter production classes have not moved into the new source set.

- [ ] **Step 3: Move and thin the adapters**

Keep the package names. `PacketEncoder` obtains the neutral encoded length, calls `out.ensureWritable(length)`, exposes the writable region as a `ByteBuffer`, delegates to `PacketCodec.encode`, and advances `writerIndex` by the bytes written. `PacketDecoder` exposes the readable region, calls `decodeNext`, leaves Netty indices unchanged on `null`, and skips exactly the consumed bytes on success. Map `ProtocolCodecException` to `EncoderException` or `CorruptedFrameException` while preserving the cause.

Make `desktop-app` depend on `project(":protocol-netty")`; retain its explicit `project(":protocol")` dependency for domain packet imports. Remove Netty sources and Netty tests from `protocol`.
Remove `io.netty:netty-all` from `protocol/build.gradle` only after those sources and tests have moved.

- [ ] **Step 4: Verify adapter and Desktop compatibility**

Run:

```powershell
.\gradlew.bat :protocol:test :protocol-netty:test :desktop-app:test --rerun-tasks
```

Expected: all three tasks pass, existing Desktop imports compile unchanged, and the protocol test runtime has no Netty.

- [ ] **Step 5: Commit the module split**

```powershell
git add settings.gradle protocol protocol-netty desktop-app/build.gradle
git commit -m "refactor(protocol): isolate Netty adapters"
```

### Task 3: Create the buildable Android Compose application

**Files:**
- Modify: `build.gradle`
- Modify: `settings.gradle`
- Modify: `common/build.gradle`
- Modify: `protocol/build.gradle`
- Modify: `protocol-netty/build.gradle`
- Create: `android-app/build.gradle`
- Create: `android-app/proguard-rules.pro`
- Create: `android-app/src/main/AndroidManifest.xml`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/AudioBridgeAndroidApplication.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/MainActivity.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/ui/SenderScreen.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/ui/SenderStatusStore.kt`
- Create: `android-app/src/main/res/values/strings.xml`
- Create: `android-app/src/main/res/values/themes.xml`
- Test: `android-app/src/test/java/io/audiobridge/androidapp/ui/SenderInputTest.kt`

**Interfaces:**
- Consumes: shared `protocol` only; no Netty dependency.
- Produces: `SenderInput.parse(host: String, port: String): Result<TransportConfigInput>` and a launchable Activity shell.

- [ ] **Step 1: Add a failing local input-validation test**

```kotlin
@Test
fun rejectsBlankHostAndOutOfRangePort() {
    assertTrue(SenderInput.parse(" ", "28766").isFailure)
    assertTrue(SenderInput.parse("192.168.1.2", "0").isFailure)
    assertTrue(SenderInput.parse("192.168.1.2", "65536").isFailure)
    assertEquals(
        TransportConfigInput("desktop.local", 28766),
        SenderInput.parse("desktop.local", "28766").getOrThrow()
    )
}
```

- [ ] **Step 2: Configure Gradle and verify the test is RED**

Pin the root plugins to AGP `8.13.2`, Kotlin Android `2.3.21`, and Kotlin Compose `2.3.21`, all `apply false`. Add `google()` to plugin and dependency repositories. Replace the root's unconditional `apply plugin: "java-library"` with explicit Java plugins in Java modules plus shared Java compile conventions, so Android is not treated as a Java-library project.

Configure `android-app` with namespace/application ID `io.audiobridge.androidapp`, SDK 36/36/29, Java/Kotlin 17, Compose enabled, and these fixed dependencies:

```groovy
implementation project(":protocol")
implementation platform("androidx.compose:compose-bom:2026.06.00")
implementation "androidx.activity:activity-compose:1.13.0"
implementation "androidx.lifecycle:lifecycle-runtime-compose:2.11.0"
implementation "androidx.compose.ui:ui"
implementation "androidx.compose.material3:material3"
implementation "org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2"
testImplementation "junit:junit:4.13.2"
testImplementation "org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2"
```

Run:

```powershell
.\gradlew.bat :android-app:testDebugUnitTest --tests io.audiobridge.androidapp.ui.SenderInputTest --rerun-tasks
```

Expected: Kotlin compilation fails because `SenderInput` is absent.

- [ ] **Step 3: Implement the minimal application shell**

Create immutable `TransportConfigInput(host, port)`, `SenderInput.parse`, an Application containing `SenderStatusStore`, a `ComponentActivity`, and `SenderScreen`. The screen has host and port fields, Start/Stop callbacks, and status text; at this task Start only validates and reports that capture wiring is not active. Add a Material theme and launcher manifest entry. Keep all UI strings in `strings.xml`.

Set shared `common` and `protocol` compilation to `options.release = 17`; keep `protocol-netty` and Desktop on Java 21. Add a dependency assertion test or Gradle inspection step that confirms `:android-app:dependencies --configuration debugRuntimeClasspath` contains no `io.netty`, `net.java.dev.jna`, or JavaFX artifacts.

- [ ] **Step 4: Verify the Android shell and whole build**

Run:

```powershell
.\gradlew.bat :android-app:testDebugUnitTest :android-app:assembleDebug --rerun-tasks
.\gradlew.bat :android-app:dependencies --configuration debugRuntimeClasspath
.\gradlew.bat clean build --rerun-tasks
```

Expected: tests/build pass; the debug APK exists; dependency output contains shared protocol but no Netty/JNA/JavaFX.

- [ ] **Step 5: Commit the Android build shell**

```powershell
git add build.gradle settings.gradle common protocol protocol-netty android-app
git commit -m "feat(android): add Compose application module"
```

### Task 4: Implement the sender state machine and status model

**Files:**
- Create: `android-app/src/main/java/io/audiobridge/androidapp/session/SenderState.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/session/SenderEvent.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/session/SenderStateMachine.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/session/SenderSnapshot.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/session/SenderMetrics.kt`
- Modify: `android-app/src/main/java/io/audiobridge/androidapp/ui/SenderStatusStore.kt`
- Test: `android-app/src/test/java/io/audiobridge/androidapp/session/SenderStateMachineTest.kt`
- Test: `android-app/src/test/java/io/audiobridge/androidapp/ui/SenderStatusStoreTest.kt`

**Interfaces:**
- Produces: `SenderStateMachine.on(event: SenderEvent): SenderSnapshot`, read-only `snapshot`, and `SenderStatusStore.publish(snapshot)`.
- State values: `IDLE`, `STARTING`, `CONNECTING`, `NEGOTIATING`, `STREAMING`, `STOPPING`, `STOPPED`, `FAILED`.

- [ ] **Step 1: Write complete transition-table tests**

Test the happy path:

```kotlin
@Test
fun happyPathRequiresHandshakeBeforeStreaming() {
    val machine = SenderStateMachine()
    assertEquals(SenderState.STARTING, machine.on(SenderEvent.StartRequested).state)
    assertEquals(SenderState.CONNECTING, machine.on(SenderEvent.ServiceStarted).state)
    assertEquals(SenderState.NEGOTIATING, machine.on(SenderEvent.TcpConnected).state)
    assertEquals(SenderState.STREAMING, machine.on(SenderEvent.HandshakeAccepted).state)
    assertEquals(SenderState.STOPPING, machine.on(SenderEvent.StopRequested).state)
    assertEquals(SenderState.STOPPED, machine.on(SenderEvent.CleanupCompleted).state)
}
```

Add parameterized/table tests for every illegal event/state pair, second start, acceptance outside `NEGOTIATING`, normal projection revocation, and each terminal error category. Verify the first failure message/cause is retained and repeated stop/cleanup events are idempotent.

- [ ] **Step 2: Run tests and verify RED**

```powershell
.\gradlew.bat :android-app:testDebugUnitTest --tests "io.audiobridge.androidapp.session.*" --rerun-tasks
```

Expected: missing sender model classes.

- [ ] **Step 3: Implement explicit event-driven transitions**

Use sealed events with data only for terminal failures. Do not expose mutable state or a setter. Invalid transitions throw `IllegalStateException` containing both state and event. `SenderSnapshot` contains `state`, nullable user message, nullable failure category, and immutable metrics snapshot. `SenderMetrics` owns atomic counters for captured/sent/dropped frames and bytes, short reads, queue watermark, and transport failures; `reset` occurs only on a new accepted Start from a terminal/idle state.

- [ ] **Step 4: Verify state and store tests**

```powershell
.\gradlew.bat :android-app:testDebugUnitTest --tests "io.audiobridge.androidapp.session.*" --tests "io.audiobridge.androidapp.ui.SenderStatusStoreTest" --rerun-tasks
```

Expected: all transition, failure retention, metrics, and StateFlow tests pass.

- [ ] **Step 5: Commit the state model**

```powershell
git add android-app/src/main/java/io/audiobridge/androidapp/session android-app/src/main/java/io/audiobridge/androidapp/ui/SenderStatusStore.kt android-app/src/test
git commit -m "feat(android): add sender state machine"
```

### Task 5: Implement the bounded reusable PCM frame pool

**Files:**
- Create: `android-app/src/main/java/io/audiobridge/androidapp/buffer/PcmFrameSlot.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/buffer/PcmFramePool.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/buffer/PcmFramePoolMetrics.kt`
- Test: `android-app/src/test/java/io/audiobridge/androidapp/buffer/PcmFramePoolTest.kt`
- Test: `android-app/src/test/java/io/audiobridge/androidapp/buffer/PcmFramePoolConcurrencyTest.kt`

**Interfaces:**
- Produces: `acquireForCapture(): PcmFrameSlot?`, `publish(slot)`, `pollReady(timeoutMillis): PcmFrameSlot?`, `releaseFromSender(slot)`, `reset()`, and `metrics()`.
- `PcmFrameSlot` exposes fixed `pcmBytes` length 3840 and `wireBytes` length 3875; ownership state is internal/debug-validated.

- [ ] **Step 1: Write ownership, overflow, and stress tests**

Cover four preallocated unique slots, publish/poll/release, FIFO order without pressure, drops-oldest when all free slots are exhausted, reset idempotence, rejection of foreign/double-published/double-released slots, and metric accuracy. The concurrency test sends at least 100000 patterned frames:

```kotlin
private fun stamp(slot: PcmFrameSlot, id: Int) {
    val buffer = ByteBuffer.wrap(slot.pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
    while (buffer.remaining() >= 4) buffer.putInt(id xor 0x5A5A5A5A)
}
```

The consumer verifies every four-byte word in a delivered slot matches one frame ID, IDs never go backward, every slot length is 3840, and completion occurs within 20 seconds. Recorded overflow/contention drops are allowed; torn ownership or mixed IDs are not.

- [ ] **Step 2: Run buffer tests and verify RED**

```powershell
.\gradlew.bat :android-app:testDebugUnitTest --tests "io.audiobridge.androidapp.buffer.*" --rerun-tasks
```

Expected: missing pool classes.

- [ ] **Step 3: Implement four-slot SPSC ownership**

Construct exactly four slots and put them in an `ArrayBlockingQueue` free queue; use a second fixed `ArrayBlockingQueue` for ready slots. Capture uses nonblocking `poll/offer`. When no free slot exists, capture polls the oldest ready slot, increments overflow/drop metrics, and reuses it; if the sender owns the only unavailable slot and no ready slot can be reclaimed, return `null` and count a contention drop. Sender may use bounded `poll(timeout, MILLISECONDS)` and must return each owned slot once. Never allocate a replacement slot after construction.

- [ ] **Step 4: Run repeated stress and unit tests**

```powershell
1..5 | ForEach-Object { .\gradlew.bat :android-app:testDebugUnitTest --tests "io.audiobridge.androidapp.buffer.*" --rerun-tasks; if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE } }
```

Expected: all five rounds pass without timeout; metrics account for every published, delivered, or explicitly dropped frame.

- [ ] **Step 5: Commit the frame pool**

```powershell
git add android-app/src/main/java/io/audiobridge/androidapp/buffer android-app/src/test/java/io/audiobridge/androidapp/buffer
git commit -m "feat(android): add bounded PCM frame pool"
```

### Task 6: Implement TCP handshake and AUDIO transport

**Files:**
- Create: `android-app/src/main/java/io/audiobridge/androidapp/network/TransportConfig.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/network/SenderTransport.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/network/TcpSenderTransport.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/network/TransportException.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/network/MonotonicClock.kt`
- Test: `android-app/src/test/java/io/audiobridge/androidapp/network/TcpSenderTransportTest.kt`

**Interfaces:**
- Produces: blocking `connectAndNegotiate()`, `sendPcm(pcmBytes, length)`, and idempotent `close()`.
- `TransportConfig(host, port, connectTimeoutMillis=3000, handshakeTimeoutMillis=3000)` validates nonblank host, port 1..65535, and positive bounded timeouts.
- `SenderTransport` is thread-confined to the transport worker except `close`, which may be called concurrently to unblock it.

- [ ] **Step 1: Write loopback server tests**

Use `ServerSocket(0)` and a bounded executor. The fake server decodes the real handshake with `PacketCodec`, asserts sequence `1`, 48000/2/16, and sends a real response in fragmented writes. Test accepted negotiation, all three rejection statuses, wrong `requestSequence`, noncanonical response format bytes, wrong response type, malformed Magic, EOF, and handshake timeout. After acceptance call `sendPcm` twice and assert AUDIO sequences `2` and `3`, `frameDuration=20`, length 3840, monotonic injected timestamps, and exact PCM bytes.

```kotlin
@Test
fun waitsForCorrelatedAcceptanceBeforeAudio() {
    loopbackServer { input, output ->
        val handshake = readPacket(input) as HandshakePacket
        writeFragmented(output, acceptedResponse(handshake.header().sequence()))
        val audio = readPacket(input) as AudioPacket
        assertEquals(2L, audio.header().sequence())
        assertEquals(3840, audio.pcmData().size)
    }.use { endpoint ->
        TcpSenderTransport(endpoint.config, fixedClock()).use { transport ->
            transport.connectAndNegotiate()
            transport.sendPcm(ByteArray(3840) { it.toByte() }, 3840)
        }
    }
}
```

- [ ] **Step 2: Run transport tests and verify RED**

```powershell
.\gradlew.bat :android-app:testDebugUnitTest --tests io.audiobridge.androidapp.network.TcpSenderTransportTest --rerun-tasks
```

Expected: missing transport classes.

- [ ] **Step 3: Implement bounded blocking transport**

Create a `Socket`, connect with the configured timeout, set `tcpNoDelay=true`, set `soTimeout` for negotiation, and allocate reusable outbound `ByteBuffer`/byte arrays once. Send one handshake using sequence 1. Accumulate socket reads into a fixed maximum-frame buffer and call `PacketCodec.decodeNext` until one response is available or timeout/EOF occurs. Validate type, correlation, status, and canonical server format. Clear `soTimeout` after acceptance.

For `sendPcm`, require exactly 3840 bytes and accepted state, create/encode the AUDIO metadata with the next sequence and monotonic microsecond timestamp into the reusable 3875-byte buffer, then `write` and `flush`. Reject calls before acceptance or after close. Synchronize only `close` state and socket publication; do not hold a monitor across connect/read/write. Close must be idempotent and must unblock pending socket operations.

- [ ] **Step 4: Verify transport and shared golden behavior**

```powershell
.\gradlew.bat :protocol:test :protocol-netty:test :android-app:testDebugUnitTest --tests io.audiobridge.androidapp.network.TcpSenderTransportTest --rerun-tasks
```

Expected: all tests pass; loopback tests finish within their explicit timeouts and leave no executor threads.

- [ ] **Step 5: Commit the transport**

```powershell
git add android-app/src/main/java/io/audiobridge/androidapp/network android-app/src/test/java/io/audiobridge/androidapp/network
git commit -m "feat(android): add TCP audio transport"
```

### Task 7: Implement exact Android playback capture

**Files:**
- Create: `android-app/src/main/java/io/audiobridge/androidapp/capture/PlaybackCaptureSource.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/capture/AudioRecordFacade.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/capture/AndroidPlaybackCaptureSource.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/capture/CaptureException.kt`
- Test: `android-app/src/test/java/io/audiobridge/androidapp/capture/PlaybackCaptureContractTest.kt`

**Interfaces:**
- Produces: `start()`, blocking `read(destination, offset, length): Int`, idempotent `stop()`, and idempotent `close()`.
- Production factory consumes an already approved `MediaProjection`; service owns projection callback/stop.

- [ ] **Step 1: Write capture contract and validation tests**

Test argument validation without Android framework execution: destination bounds, four-byte alignment for offset/length/result, errors returned by an injected `AudioRecordFacade`, start only once, read only while started, `stop` before/after start, and exact-once release. Use a fake facade returning `ERROR_DEAD_OBJECT`, `ERROR_INVALID_OPERATION`, zero, aligned short reads, and a deliberately misaligned result.

- [ ] **Step 2: Run capture tests and verify RED**

```powershell
.\gradlew.bat :android-app:testDebugUnitTest --tests io.audiobridge.androidapp.capture.PlaybackCaptureContractTest --rerun-tasks
```

Expected: missing capture classes.

- [ ] **Step 3: Implement the framework adapter**

Build `AudioPlaybackCaptureConfiguration` with the approved projection and matching usages `USAGE_MEDIA`, `USAGE_GAME`, and `USAGE_UNKNOWN`. Build `AudioFormat` with 48000 Hz, `CHANNEL_IN_STEREO`, and `ENCODING_PCM_16BIT`. Choose an internal AudioRecord buffer that is at least `getMinBufferSize` and at least four 3840-byte frames. Verify `STATE_INITIALIZED`, call `startRecording`, and use `read(byte[], offset, length, READ_BLOCKING)`.

Translate negative framework results and misaligned positive results into `CaptureException`. `stop` catches the known illegal-state condition only when already stopped/released; unexpected failures remain visible and cleanup continues. `close` always attempts release exactly once.

- [ ] **Step 4: Verify local contract and APK compilation**

```powershell
.\gradlew.bat :android-app:testDebugUnitTest --tests io.audiobridge.androidapp.capture.PlaybackCaptureContractTest --rerun-tasks
.\gradlew.bat :android-app:assembleDebug --rerun-tasks
```

Expected: local tests and Android framework compilation pass.

- [ ] **Step 5: Commit playback capture**

```powershell
git add android-app/src/main/java/io/audiobridge/androidapp/capture android-app/src/test/java/io/audiobridge/androidapp/capture
git commit -m "feat(android): add playback capture source"
```

### Task 8: Orchestrate capture, queue, transport, and cleanup

**Files:**
- Create: `android-app/src/main/java/io/audiobridge/androidapp/session/SenderController.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/session/SenderDependencies.kt`
- Test: `android-app/src/test/java/io/audiobridge/androidapp/session/SenderControllerTest.kt`
- Test: `android-app/src/test/java/io/audiobridge/androidapp/session/SenderControllerConcurrencyTest.kt`

**Interfaces:**
- Consumes: Tasks 4–7 state machine, pool, transport, and capture contracts.
- Produces: nonblocking `start(config)`, nonblocking idempotent `requestStop(reason)`, and `awaitTermination(timeoutMillis)` for service/tests only.

- [ ] **Step 1: Write lifecycle and pipeline tests with deterministic fakes**

Cover connect/handshake before capture start, short aligned reads accumulating to 3840 bytes, no partial final packet, ordered send/release, overflow metrics, transport rejection, capture failure, send failure, user stop, projection revocation, repeated stop, stop during handshake, and cleanup failure suppression. Assert each fake resource receives exactly one close/release and state reaches `STOPPED` or `FAILED`.

The concurrency test drives more than 100000 patterned frames through fake capture and transport with a 30-second timeout. It allows pool metrics to report drops, but every sent frame must contain one complete pattern and the controller must terminate without named worker leakage.

- [ ] **Step 2: Run controller tests and verify RED**

```powershell
.\gradlew.bat :android-app:testDebugUnitTest --tests "io.audiobridge.androidapp.session.SenderController*" --rerun-tasks
```

Expected: missing controller/dependency types.

- [ ] **Step 3: Implement structured orchestration**

`start` launches one lifecycle coroutine on an injected control dispatcher. It transitions through STARTING/CONNECTING/NEGOTIATING, calls blocking transport negotiation on an injected IO dispatcher, starts capture only after acceptance, then launches one capture worker and one sender worker.

The capture worker acquires a slot, loops aligned reads until exactly 3840 bytes are filled, counts short reads, and publishes. On stop it discards an incomplete slot and returns it. The sender worker bounded-polls ready slots, calls `sendPcm`, and returns each slot in `finally`.

The first worker failure atomically records the terminal error and schedules cleanup on the control scope. Cleanup order is: close transport to unblock I/O, stop capture, cancel/join workers with bounded waits, close capture, reset pool, transition cleanup complete, publish snapshot. Never join the current worker from itself. Later cleanup failures are retained as suppressed diagnostics without replacing the first user-visible cause.

- [ ] **Step 4: Run controller tests repeatedly**

```powershell
1..3 | ForEach-Object { .\gradlew.bat :android-app:testDebugUnitTest --tests "io.audiobridge.androidapp.session.SenderController*" --rerun-tasks; if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE } }
```

Expected: all rounds pass within timeout; no sent frame is partial/torn and every resource is released once.

- [ ] **Step 5: Commit orchestration**

```powershell
git add android-app/src/main/java/io/audiobridge/androidapp/session android-app/src/test/java/io/audiobridge/androidapp/session
git commit -m "feat(android): orchestrate bounded audio sending"
```

### Task 9: Wire MediaProjection foreground service and Compose UI

**Files:**
- Modify: `android-app/src/main/AndroidManifest.xml`
- Modify: `android-app/src/main/java/io/audiobridge/androidapp/MainActivity.kt`
- Modify: `android-app/src/main/java/io/audiobridge/androidapp/ui/SenderScreen.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/service/AudioCaptureService.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/service/ServiceCommand.kt`
- Create: `android-app/src/main/java/io/audiobridge/androidapp/service/ServiceNotification.kt`
- Modify: `android-app/src/main/res/values/strings.xml`
- Test: `android-app/src/test/java/io/audiobridge/androidapp/service/ServiceCommandTest.kt`
- Test: `android-app/src/test/java/io/audiobridge/androidapp/ui/SenderScreenStateTest.kt`

**Interfaces:**
- Activity actions: validated Start launches MediaProjection consent; Stop sends explicit service stop action.
- Service actions: `START` carries host, port, result code, and one-time projection data; `STOP` is idempotent.
- Application `SenderStatusStore` is the only Activity/service status bridge.

- [ ] **Step 1: Write service-command and UI-state tests**

Test that START rejects missing/invalid extras before creating resources, STOP is valid without an active controller, duplicate START is rejected, `START_NOT_STICKY` is returned, and a terminal snapshot disables Stop/enables Start. Test input error, permission denial, connecting, streaming metrics, and failure text rendering through pure state-to-view-model functions.

- [ ] **Step 2: Run focused tests and verify RED**

```powershell
.\gradlew.bat :android-app:testDebugUnitTest --tests "io.audiobridge.androidapp.service.*" --tests "io.audiobridge.androidapp.ui.*" --rerun-tasks
```

Expected: missing service command/parser classes and final UI mapping.

- [ ] **Step 3: Implement Android lifecycle wiring**

Manifest permissions:

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.RECORD_AUDIO" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
```

Declare the service as not exported with `android:foregroundServiceType="mediaProjection"`.

Activity validates host/port, requests `RECORD_AUDIO` and notification permission as appropriate, then launches `MediaProjectionManager.createScreenCaptureIntent()`. On consent, send the one-time result data directly to `startForegroundService`; on denial publish a nonfatal idle message. Do not persist the projection intent.

Service calls `startForeground` immediately, obtains `MediaProjection`, registers a callback before capture, builds production dependencies, and starts the controller. Projection callback calls `requestStop(PROJECTION_REVOKED)`. The notification has an explicit immutable Stop `PendingIntent`. User stop, controller termination, `onDestroy`, and projection callback converge on one atomic cleanup path that stops projection, foreground mode, and the service. Do not restart from a stale token.

Compose collects the application store with lifecycle awareness and displays host/port, Start/Stop availability, state, failure, sent frames, dropped frames, and queue watermark. It never holds the service/controller or performs blocking work.

- [ ] **Step 4: Verify unit tests, lint, manifest, and APK**

```powershell
.\gradlew.bat :android-app:testDebugUnitTest --rerun-tasks
.\gradlew.bat :android-app:lintDebug --rerun-tasks
.\gradlew.bat :android-app:assembleDebug --rerun-tasks
```

Expected: all tests pass, lint has no errors, manifest merge shows the mediaProjection service type, and the debug APK is produced.

- [ ] **Step 5: Commit service and UI integration**

```powershell
git add android-app
git commit -m "feat(android): wire capture foreground service"
```

### Task 10: Synchronize documentation and perform fresh acceptance

**Files:**
- Modify: `README.md`
- Modify: `docs/00-project/01-CurrentStatus.md`
- Modify: `docs/02-architecture/03-ThreadModel.md`
- Modify: `docs/02-architecture/05-AudioPipeline.md`
- Modify: `docs/02-architecture/06-StateMachine.md`
- Modify: `docs/03-protocol/01-ProtocolSpecification.md`
- Modify: `docs/03-protocol/02-PacketStructure.md`
- Modify: `docs/03-protocol/03-SerializationDesign.md`
- Modify: `docs/03-protocol/04-ProtocolMessageDefinition.md`
- Create: `docs/04-android/01-AndroidSenderArchitecture.md`
- Create: `docs/04-android/02-AndroidDeviceVerification.md`

**Interfaces:**
- Consumes: final implemented behavior and fresh test result XML.
- Produces: honest build status, exact usage steps, known platform/endpoint restrictions, and reproducible commands.

- [ ] **Step 1: Update documentation from implemented facts**

Document the module split, Java 17/21 boundary, exact Wire bytes, `frameDuration` milliseconds, sender state machine, four-slot ownership flow, foreground-service lifecycle, source-app capture restrictions, same-user-profile restriction, manual IP flow, and the absence of Discovery/reconnect. State that Android waits for `ACCEPTED` and that the Desktop strict WASAPI endpoint must support 48 kHz shared mode.

In CurrentStatus separate:

- automated JVM/Android build evidence;
- whether a device was connected;
- whether capture consent/capturable media/real audio output were observed;
- any endpoint rejection; and
- remaining MVP work.

- [ ] **Step 2: Run the complete fresh validation suite**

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

Expected: every command exits 0. Read each XML test suite under the three JVM/Android test-result directories and record literal suite/test/failure/error/skipped totals in CurrentStatus.

- [ ] **Step 3: Perform available device checks without overstating results**

Run:

```powershell
adb devices -l
```

If one authorized device is listed, install with:

```powershell
adb install -r android-app\build\outputs\apk\debug\android-app-debug.apk
```

Start the Desktop receiver, ensure its default Windows endpoint is 48 kHz stereo, enter the PC LAN address, grant permissions/consent, play capturable media, and record whether Desktop reaches STREAMING and produces audible output. Then test Stop, consent denial, unavailable Desktop, network loss, and projection revocation. Use `adb shell dumpsys activity services io.audiobridge.androidapp` after Stop to confirm no active service.

If no authorized device exists, do not install or claim end-to-end success. Record the device smoke test as the explicit remaining acceptance item with the exact commands above.

- [ ] **Step 4: Re-run verification after documentation changes**

```powershell
git diff --check
.\gradlew.bat clean build --rerun-tasks
```

Expected: clean whitespace validation and successful aggregate build from a cleaned workspace.

- [ ] **Step 5: Commit the verified implementation status**

```powershell
git add README.md docs android-app protocol protocol-netty common desktop-app build.gradle settings.gradle
git commit -m "docs(android): record sender core verification"
```

Do not push, open a PR, merge, or mark real-device acceptance complete without separately reporting the final repository state and receiving the appropriate authorization.
