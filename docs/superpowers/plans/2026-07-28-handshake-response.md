# Handshake Response Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a fixed, independently correlated Desktop-to-Android HandshakeResponse so a sender receives one machine-readable acceptance or rejection before AUDIO is allowed.

**Architecture:** The protocol module adds packet type `0x07`, a 15-byte immutable response model, symmetric codec support, and shared literal golden vectors. `AudioSession` converts decoded handshake semantics into an immutable decision, `SessionManager` returns that decision without allocating on non-handshake routes, and `AudioChannelHandler` owns per-Channel outbound sequencing plus non-blocking write/close ordering.

**Tech Stack:** Java 21, Netty 4.1.108.Final, Gradle 8.14, JUnit 5.10.2

## Global Constraints

- Work only on `feature/handshake-response`, based on merged `develop` commit `b3cadd5`.
- Keep the common Header at 24 bytes, Magic at `0xAB55`, and Wire Version at `1`.
- Keep `HANDSHAKE (0x02)` at exactly six payload bytes; add `HANDSHAKE_RESPONSE (0x07)` without repurposing another type.
- Keep AUDIO, HEARTBEAT, and CONTROL encodings byte-for-byte unchanged.
- Response payload is exactly 15 bytes: `requestSequence:u64 | status:u8 | serverSampleRate:i32 | serverChannels:u8 | serverBitDepth:u8`.
- Response status values are exactly `0 ACCEPTED`, `1 UNSUPPORTED_AUDIO_FORMAT`, `2 INVALID_STATE`, and `3 SERVER_ERROR`.
- Response format fields always carry `48000 / 2 / 16`; no diagnostic strings travel over the Wire.
- Unsupported Header versions and malformed frames remain fatal Decoder errors with no response.
- Netty EventLoop code must not block, join Renderer threads, or call an audio device.
- AUDIO routing must not allocate a new route-result object per packet.
- Do not add Android, JavaFX, JNA, WASAPI, UDP Discovery, DISCONNECT, heartbeat ACK, or a general response framework.
- Write each production behavior through a visible RED/GREEN test cycle.
- Required final validation is the three repository Gradle commands with `--rerun-tasks`, plus `git diff --check`.

## File Map

Create protocol production files:

- `protocol/src/main/java/io/audiobridge/protocol/message/HandshakeResponseStatus.java`
- `protocol/src/main/java/io/audiobridge/protocol/message/HandshakeResponsePacket.java`

Modify protocol production files:

- `protocol/src/main/java/io/audiobridge/protocol/PacketType.java`
- `protocol/src/main/java/io/audiobridge/protocol/codec/PacketEncoder.java`
- `protocol/src/main/java/io/audiobridge/protocol/codec/PacketDecoder.java`

Create protocol test assets:

- `protocol/src/test/java/io/audiobridge/protocol/codec/HandshakeGoldenVectorTest.java`
- `protocol/src/test/resources/golden/handshake-v1.properties`

Modify protocol tests:

- `protocol/src/test/java/io/audiobridge/protocol/codec/PacketCodecTest.java`
- `protocol/src/test/java/io/audiobridge/protocol/codec/PacketDecoderValidationTest.java`

Create Desktop production files:

- `desktop-app/src/main/java/io/audiobridge/desktop/session/HandshakeDecision.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/session/SessionRouteResult.java`

Modify Desktop production files:

- `desktop-app/src/main/java/io/audiobridge/desktop/session/AudioSession.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/session/SessionManager.java`
- `desktop-app/src/main/java/io/audiobridge/desktop/handler/AudioChannelHandler.java`

Modify Desktop tests:

- `desktop-app/src/test/java/io/audiobridge/desktop/session/AudioSessionTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/session/SessionManagerTest.java`
- `desktop-app/src/test/java/io/audiobridge/desktop/handler/AudioChannelHandlerTest.java`

Update documentation:

- `docs/03-protocol/01-ProtocolSpecification.md`
- `docs/03-protocol/02-PacketStructure.md`
- `docs/03-protocol/03-SerializationDesign.md`
- `docs/03-protocol/04-ProtocolMessageDefinition.md`
- `docs/02-architecture/04-NetworkArchitecture.md`
- `docs/02-architecture/06-StateMachine.md`
- `docs/02-architecture/07-SequenceDiagram.md`
- `docs/04-desktop/03-DesktopClassDesign.md`
- `docs/04-desktop/05-AudioSessionAndBufferDesign.md`
- `docs/00-project/01-CurrentStatus.md`

---

### Task 1: HandshakeResponse model, codec, framing, and golden vectors

**Files:**
- Create: `protocol/src/main/java/io/audiobridge/protocol/message/HandshakeResponseStatus.java`
- Create: `protocol/src/main/java/io/audiobridge/protocol/message/HandshakeResponsePacket.java`
- Modify: `protocol/src/main/java/io/audiobridge/protocol/PacketType.java`
- Modify: `protocol/src/main/java/io/audiobridge/protocol/codec/PacketEncoder.java`
- Modify: `protocol/src/main/java/io/audiobridge/protocol/codec/PacketDecoder.java`
- Create: `protocol/src/test/java/io/audiobridge/protocol/codec/HandshakeGoldenVectorTest.java`
- Create: `protocol/src/test/resources/golden/handshake-v1.properties`
- Modify test: `protocol/src/test/java/io/audiobridge/protocol/codec/PacketCodecTest.java`
- Modify test: `protocol/src/test/java/io/audiobridge/protocol/codec/PacketDecoderValidationTest.java`

**Interfaces:**
- Produces: `PacketType.HANDSHAKE_RESPONSE` with Wire value `(byte) 0x07`
- Produces: `HandshakeResponseStatus.from(byte)` and `value()`
- Produces: `HandshakeResponsePacket(long sequence, long timestamp, long requestSequence, HandshakeResponseStatus status, int serverSampleRate, byte serverChannels, byte serverBitDepth)`
- Produces accessors: `requestSequence()`, `status()`, `serverSampleRate()`, `serverChannels()`, `serverBitDepth()`
- Guarantees: response Header payload length is 15 and complete encoded length is 39

- [ ] **Step 1: Add failing response round-trip and framing tests**

Add imports for `HandshakeResponsePacket` and `HandshakeResponseStatus` to `PacketCodecTest`, then add:

```java
@Test
void roundTripsEveryHandshakeResponseStatusWithFixedPayload() {
    for(HandshakeResponseStatus status : HandshakeResponseStatus.values()) {
        HandshakeResponsePacket decoded = assertInstanceOf(
                HandshakeResponsePacket.class,
                roundTrip(new HandshakeResponsePacket(
                        21L,
                        22L,
                        11L,
                        status,
                        48_000,
                        (byte) 2,
                        (byte) 16
                ))
        );

        assertHeader(decoded, PacketType.HANDSHAKE_RESPONSE, 21L, 22L, 15);
        assertEquals(11L, decoded.requestSequence());
        assertEquals(status, decoded.status());
        assertEquals(48_000, decoded.serverSampleRate());
        assertEquals((byte) 2, decoded.serverChannels());
        assertEquals((byte) 16, decoded.serverBitDepth());
    }
}

@Test
void handshakeResponseEncodingWritesExactlyThirtyNineBytes() {
    ByteBuf encoded = encode(new HandshakeResponsePacket(
            1L, 2L, 3L, HandshakeResponseStatus.ACCEPTED,
            48_000, (byte) 2, (byte) 16
    ));
    try {
        assertEquals(39, encoded.readableBytes());
        assertEquals(15, encoded.getInt(20));
    } finally {
        encoded.release();
    }
}
```

Add a response-specific half packet and a sticky pair containing a response followed by a
Heartbeat. Use literal response fields and assert both decoded types and sequences.

- [ ] **Step 2: Add failing malformed-response tests**

Add these cases to `PacketDecoderValidationTest`:

```java
@Test
void rejectsHandshakeResponseWithWrongFixedLength() {
    ByteBuf tooShort = header(
            PacketHeader.MAGIC,
            PacketHeader.VERSION,
            PacketType.HANDSHAKE_RESPONSE,
            14
    ).writeZero(14);
    assertCorrupted(tooShort);

    ByteBuf tooLong = header(
            PacketHeader.MAGIC,
            PacketHeader.VERSION,
            PacketType.HANDSHAKE_RESPONSE,
            16
    ).writeZero(16);
    assertCorrupted(tooLong);
}

@Test
void rejectsUnknownHandshakeResponseStatus() {
    ByteBuf frame = header(
            PacketHeader.MAGIC,
            PacketHeader.VERSION,
            PacketType.HANDSHAKE_RESPONSE,
            15
    ).writeLong(7L)
            .writeByte(0x7F)
            .writeInt(48_000)
            .writeByte(2)
            .writeByte(16);
    assertCorrupted(frame);
}
```

Add an Encoder mismatch case to `PacketCodecTest`. Keep the response model non-final, consistent
with the existing packet models, and override only the test instance's Header:

```java
@Test
void rejectsHandshakeResponseWhoseDeclaredLengthDoesNotMatchEncoding() {
    HandshakeResponsePacket packet = new HandshakeResponsePacket(
            1L, 2L, 3L, HandshakeResponseStatus.ACCEPTED,
            48_000, (byte) 2, (byte) 16
    ) {
        @Override
        public PacketHeader header() {
            return new PacketHeader(
                    PacketType.HANDSHAKE_RESPONSE,
                    1L,
                    2L,
                    14
            );
        }
    };
    EmbeddedChannel encoder = new EmbeddedChannel(new PacketEncoder());
    try {
        assertThrows(EncoderException.class, () -> encoder.writeOutbound(packet));
    } finally {
        encoder.finishAndReleaseAll();
    }
}
```

- [ ] **Step 3: Add literal golden-vector fixtures and a failing verifier**

Create `handshake-v1.properties` with these exact complete-frame values:

```properties
request.valid=AB55010201020304050607081112131415161718000000060000BB800210
response.accepted=AB550107212223242526272831323334353637380000000F0102030405060708000000BB800210
response.unsupported_audio_format=AB550107212223242526272831323334353637380000000F0102030405060708010000BB800210
response.invalid_state=AB550107212223242526272831323334353637380000000F0102030405060708020000BB800210
response.server_error=AB550107212223242526272831323334353637380000000F0102030405060708030000BB800210
```

Create `HandshakeGoldenVectorTest`. Load the classpath resource through
`getResourceAsStream`, parse each value with `HexFormat.of().parseHex`, decode it through a real
`EmbeddedChannel(new PacketDecoder())`, and assert literal fields. Independently construct the
corresponding packet and require the encoded bytes to equal the same fixture:

```java
@Test
void acceptedResponseGoldenVectorMatchesBothCodecDirections() throws Exception {
    byte[] expected = vector("response.accepted");
    HandshakeResponsePacket decoded = assertInstanceOf(
            HandshakeResponsePacket.class,
            decode(expected)
    );

    assertEquals(0x2122232425262728L, decoded.header().sequence());
    assertEquals(0x3132333435363738L, decoded.header().timestamp());
    assertEquals(0x0102030405060708L, decoded.requestSequence());
    assertEquals(HandshakeResponseStatus.ACCEPTED, decoded.status());
    assertEquals(48_000, decoded.serverSampleRate());
    assertEquals((byte) 2, decoded.serverChannels());
    assertEquals((byte) 16, decoded.serverBitDepth());

    assertArrayEquals(expected, encodeBytes(new HandshakeResponsePacket(
            0x2122232425262728L,
            0x3132333435363738L,
            0x0102030405060708L,
            HandshakeResponseStatus.ACCEPTED,
            48_000,
            (byte) 2,
            (byte) 16
    )));
}
```

Use the same independent assertions for the request and the three rejection fixtures; do not
derive expected fields from decoded packets.

- [ ] **Step 4: Run protocol tests and verify RED**

```powershell
.\gradlew.bat :protocol:test --tests "*PacketCodecTest" --tests "*PacketDecoderValidationTest" --tests "*HandshakeGoldenVectorTest" --rerun-tasks
```

Expected: test compilation fails because `HANDSHAKE_RESPONSE`, `HandshakeResponsePacket`, and
`HandshakeResponseStatus` do not exist.

- [ ] **Step 5: Implement the minimal response enum and model**

Create the enum with exact values and defensive decoding:

```java
public enum HandshakeResponseStatus {
    ACCEPTED((byte) 0x00),
    UNSUPPORTED_AUDIO_FORMAT((byte) 0x01),
    INVALID_STATE((byte) 0x02),
    SERVER_ERROR((byte) 0x03);

    private final byte value;

    HandshakeResponseStatus(byte value) {
        this.value = value;
    }

    public byte value() {
        return value;
    }

    public static HandshakeResponseStatus from(byte value) {
        for(HandshakeResponseStatus status : values()) {
            if(status.value == value) {
                return status;
            }
        }
        throw new IllegalArgumentException(
                "Unknown handshake response status: " + Byte.toUnsignedInt(value)
        );
    }
}
```

Create `HandshakeResponsePacket` with final payload fields, `Objects.requireNonNull(status)`, a
Header using `PacketType.HANDSHAKE_RESPONSE`, and declared payload length 15. Add
`HANDSHAKE_RESPONSE((byte) 0x07)` after `DISCONNECT` in `PacketType`.

- [ ] **Step 6: Implement symmetric Encoder and Decoder branches**

In `PacketEncoder.payloadLength`, return 15 for `HandshakeResponsePacket`. In `encode`, write:

```java
out.writeLong(response.requestSequence());
out.writeByte(response.status().value());
out.writeInt(response.serverSampleRate());
out.writeByte(response.serverChannels());
out.writeByte(response.serverBitDepth());
```

In `PacketDecoder.decodePayload`, add:

```java
case HANDSHAKE_RESPONSE -> {
    requireLength(type, payload, 15);
    long requestSequence = payload.readLong();
    byte statusValue = payload.readByte();
    HandshakeResponseStatus status;
    try {
        status = HandshakeResponseStatus.from(statusValue);
    } catch(IllegalArgumentException e) {
        throw new CorruptedFrameException(e.getMessage(), e);
    }
    yield new HandshakeResponsePacket(
            sequence,
            timestamp,
            requestSequence,
            status,
            payload.readInt(),
            payload.readByte(),
            payload.readByte()
    );
}
```

Keep only DISCOVERY and DISCONNECT in the reserved-type rejection branches.

- [ ] **Step 7: Run protocol tests and verify GREEN**

```powershell
.\gradlew.bat :protocol:test --rerun-tasks
```

Expected: all protocol tests pass, including literal golden vectors, malformed response lengths,
unknown status, half packet, and sticky packet.

- [ ] **Step 8: Commit the protocol increment**

```powershell
git add protocol/src/main protocol/src/test
git commit -m "feat(protocol): add handshake response message"
```

---

### Task 2: Typed Session handshake decisions

**Files:**
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/session/HandshakeDecision.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/session/AudioSession.java`
- Modify test: `desktop-app/src/test/java/io/audiobridge/desktop/session/AudioSessionTest.java`

**Interfaces:**
- Produces: `HandshakeDecision(long requestSequence, HandshakeResponseStatus status)`
- Produces: `HandshakeDecision.closeAfterWrite()` returning `status != ACCEPTED`
- Changes: `AudioSession.onHandshake(HandshakePacket)` returns `HandshakeDecision`
- Preserves: all Session state changes remain internal to `AudioSession.transition`

- [ ] **Step 1: Rewrite handshake tests around typed decisions before changing production**

In `AudioSessionTest`, capture the success decision:

```java
HandshakeDecision decision = session.onHandshake(handshake(48_000, 2, 16));

assertAll(
        () -> assertEquals(HandshakeResponseStatus.ACCEPTED, decision.status()),
        () -> assertEquals(1L, decision.requestSequence()),
        () -> assertFalse(decision.closeAfterWrite()),
        () -> assertEquals(SessionState.READY, session.state()),
        () -> assertTrue(pipeline.metrics().running()),
        () -> assertEquals(1, renderer.startCount())
);
```

Replace exception-based format rejection assertions with literal decisions for sample rate,
channels, and bit depth:

```java
HandshakeDecision decision = session.onHandshake(packet);
assertEquals(HandshakeResponseStatus.UNSUPPORTED_AUDIO_FORMAT, decision.status());
assertTrue(decision.closeAfterWrite());
assertEquals(SessionState.FAILED, session.state());
assertEquals(1, session.metrics().protocolErrorCount());
```

Change duplicate-handshake expectations to `INVALID_STATE`, and Renderer start failure
expectations to `SERVER_ERROR`. Preserve assertions for stopped Pipeline/Renderer, error counters,
failure reason, and termination non-blocking behavior.

- [ ] **Step 2: Run AudioSession tests and verify RED**

```powershell
.\gradlew.bat :desktop-app:test --tests "*AudioSessionTest" --rerun-tasks
```

Expected: test compilation fails because `HandshakeDecision` does not exist and the current
`onHandshake` returns `void`.

- [ ] **Step 3: Add the immutable decision and derive close policy**

```java
public record HandshakeDecision(
        long requestSequence,
        HandshakeResponseStatus status
) {
    public HandshakeDecision {
        Objects.requireNonNull(status, "Handshake response status must not be null");
    }

    public boolean closeAfterWrite() {
        return status != HandshakeResponseStatus.ACCEPTED;
    }
}
```

- [ ] **Step 4: Implement semantic decisions inside AudioSession**

Change `onHandshake` to return a decision. Preserve the initial counter/touch behavior, then use
these branches:

```java
long requestSequence = packet.header().sequence();
if(state != SessionState.CONNECTED) {
    failProtocol("Duplicate handshake in state " + state);
    return new HandshakeDecision(
            requestSequence,
            HandshakeResponseStatus.INVALID_STATE
    );
}

transition(SessionEvent.HANDSHAKE_RECEIVED);
String formatFailure = handshakeFormatFailure(packet);
if(formatFailure != null) {
    failProtocol(formatFailure);
    return new HandshakeDecision(
            requestSequence,
            HandshakeResponseStatus.UNSUPPORTED_AUDIO_FORMAT
    );
}
```

Start Pipeline and Renderer in the existing order. On either `RuntimeException`, call
`failPipeline` with the existing local detail and return `SERVER_ERROR` without exposing that
detail in the decision. On success, transition with `HANDSHAKE_ACCEPTED` and return `ACCEPTED`.

Replace throwing `validateHandshake` with `handshakeFormatFailure` that returns exactly one local
reason string or `null`; keep sample-rate, channel-count, and bit-depth checks literal and in that
order.

- [ ] **Step 5: Run Session tests and verify GREEN**

```powershell
.\gradlew.bat :desktop-app:test --tests "*AudioSessionTest" --rerun-tasks
```

Expected: every AudioSession test passes; semantic handshake rejections are typed decisions while
AUDIO/CONTROL protocol violations still throw `SessionException`.

- [ ] **Step 6: Commit the Session decision behavior**

```powershell
git add desktop-app/src/main/java/io/audiobridge/desktop/session/HandshakeDecision.java desktop-app/src/main/java/io/audiobridge/desktop/session/AudioSession.java desktop-app/src/test/java/io/audiobridge/desktop/session/AudioSessionTest.java
git commit -m "feat(desktop): return typed handshake decisions"
```

---

### Task 3: Non-allocating SessionManager route results and direction enforcement

**Files:**
- Create: `desktop-app/src/main/java/io/audiobridge/desktop/session/SessionRouteResult.java`
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/session/SessionManager.java`
- Modify test: `desktop-app/src/test/java/io/audiobridge/desktop/session/SessionManagerTest.java`

**Interfaces:**
- Produces: singleton `SessionRouteResult.noResponse()`
- Produces: `SessionRouteResult.handshake(HandshakeDecision)`
- Produces: `hasHandshakeDecision()` and guarded `handshakeDecision()` accessors
- Changes: `SessionManager.route(ChannelId, Packet)` returns `SessionRouteResult`
- Guarantees: AUDIO, HEARTBEAT, and CONTROL routes return the same singleton instance

- [ ] **Step 1: Add failing route-result and direction tests**

Extend `managesAndRoutesASessionByChannelId`:

```java
SessionRouteResult handshakeResult = manager.route(channel.id(), handshake());
HandshakeDecision decision = handshakeResult.handshakeDecision();
assertEquals(HandshakeResponseStatus.ACCEPTED, decision.status());

SessionRouteResult heartbeatResult = manager.route(
        channel.id(),
        new HeartbeatPacket(2, 3)
);
SessionRouteResult audioResult = manager.route(channel.id(), audio());
SessionRouteResult controlResult = manager.route(
        channel.id(),
        new ControlPacket(4, 5, ControlPacket.ControlCommand.START)
);
assertSame(SessionRouteResult.noResponse(), heartbeatResult);
assertSame(SessionRouteResult.noResponse(), audioResult);
assertSame(SessionRouteResult.noResponse(), controlResult);
```

Add a direction test that opens a Session, routes a constructed `HandshakeResponsePacket`, and
asserts `SessionException`, `FAILED`, one protocol error, stopped components, and a reason
containing `direction`.

- [ ] **Step 2: Run SessionManager tests and verify RED**

```powershell
.\gradlew.bat :desktop-app:test --tests "*SessionManagerTest" --rerun-tasks
```

Expected: test compilation fails because `SessionRouteResult` and the new route return type do not
exist.

- [ ] **Step 3: Implement a singleton no-response result**

Create a final class with one private singleton and no Optional allocation:

```java
public final class SessionRouteResult {
    private static final SessionRouteResult NO_RESPONSE =
            new SessionRouteResult(null);

    private final HandshakeDecision handshakeDecision;

    private SessionRouteResult(HandshakeDecision handshakeDecision) {
        this.handshakeDecision = handshakeDecision;
    }

    public static SessionRouteResult noResponse() {
        return NO_RESPONSE;
    }

    public static SessionRouteResult handshake(HandshakeDecision decision) {
        return new SessionRouteResult(Objects.requireNonNull(
                decision,
                "Handshake decision must not be null"
        ));
    }

    public boolean hasHandshakeDecision() {
        return handshakeDecision != null;
    }

    public HandshakeDecision handshakeDecision() {
        if(handshakeDecision == null) {
            throw new IllegalStateException("Route result has no handshake decision");
        }
        return handshakeDecision;
    }
}
```

- [ ] **Step 4: Return the result from SessionManager and reject response direction**

For HANDSHAKE, return `SessionRouteResult.handshake(session.onHandshake(handshake))`. For AUDIO,
HEARTBEAT, and CONTROL, invoke the existing Session method and return
`SessionRouteResult.noResponse()`.

Add an explicit `HandshakeResponsePacket` branch before the generic unsupported-packet branch:

```java
String reason = "HANDSHAKE_RESPONSE is not valid from client to Desktop";
session.onProtocolError(reason);
throw new SessionException(reason);
```

The generic unsupported packet behavior remains unchanged.

- [ ] **Step 5: Run SessionManager and AudioSession tests and verify GREEN**

```powershell
.\gradlew.bat :desktop-app:test --tests "*SessionManagerTest" --tests "*AudioSessionTest" --rerun-tasks
```

Expected: all selected tests pass and repeated non-handshake routes return the exact singleton.

- [ ] **Step 6: Commit route result behavior**

```powershell
git add desktop-app/src/main/java/io/audiobridge/desktop/session/SessionRouteResult.java desktop-app/src/main/java/io/audiobridge/desktop/session/SessionManager.java desktop-app/src/test/java/io/audiobridge/desktop/session/SessionManagerTest.java
git commit -m "feat(desktop): expose handshake route decisions"
```

---

### Task 4: Netty response writing, sequencing, and close ordering

**Files:**
- Modify: `desktop-app/src/main/java/io/audiobridge/desktop/handler/AudioChannelHandler.java`
- Modify test: `desktop-app/src/test/java/io/audiobridge/desktop/handler/AudioChannelHandlerTest.java`

**Interfaces:**
- Keeps: public `AudioChannelHandler(SessionManager)` constructor
- Adds for deterministic tests: package-private `AudioChannelHandler(SessionManager, LongSupplier timestampMicros)`
- Owns: `long nextOutboundSequence`, initialized to 1 and accessed only on the Channel EventLoop
- Emits: one `HandshakeResponsePacket` for every returned `HandshakeDecision`

- [ ] **Step 1: Add failing accepted-response and sequence tests**

Add a deterministic handler factory using timestamp `99L`, then assert a valid handshake emits:

```java
EmbeddedChannel channel = channel(manager, () -> 99L);
channel.writeInbound(new HandshakePacket(41L, 42L, 48_000, (byte) 2, (byte) 16));

HandshakeResponsePacket accepted = assertInstanceOf(
        HandshakeResponsePacket.class,
        channel.readOutbound()
);
assertEquals(1L, accepted.header().sequence());
assertEquals(99L, accepted.header().timestamp());
assertEquals(41L, accepted.requestSequence());
assertEquals(HandshakeResponseStatus.ACCEPTED, accepted.status());
assertEquals(48_000, accepted.serverSampleRate());
assertEquals((byte) 2, accepted.serverChannels());
assertEquals((byte) 16, accepted.serverBitDepth());
assertTrue(channel.isOpen());
assertEquals(SessionState.READY, session.state());
```

Send a duplicate handshake with request sequence 51 and assert the second response Header sequence
is 2, `requestSequence` is 51, and status is `INVALID_STATE`.

- [ ] **Step 2: Add failing rejection and server-error response tests**

Split the existing combined incompatible/duplicate test into explicit cases. Assert an
incompatible format emits `UNSUPPORTED_AUDIO_FORMAT`, and a Renderer configured with
`failStartWith` emits `SERVER_ERROR`. Both responses must contain 48000/2/16 and neither may
contain exception text.

- [ ] **Step 3: Add a controllable outbound future for close-order and write-failure tests**

Add this test-only outbound handler:

```java
private static final class ControllableWriteHandler
        extends ChannelOutboundHandlerAdapter {
    private Object message;
    private ChannelPromise promise;

    @Override
    public void write(
            ChannelHandlerContext ctx,
            Object message,
            ChannelPromise promise
    ) {
        this.message = message;
        this.promise = promise;
    }

    private HandshakeResponsePacket response() {
        return assertInstanceOf(HandshakeResponsePacket.class, message);
    }

    private void succeed() {
        promise.setSuccess();
    }

    private void fail(Throwable failure) {
        promise.setFailure(failure);
    }
}
```

Construct the pipeline as `new EmbeddedChannel(writeControl, new AudioChannelHandler(...))`.
For a rejection, assert the Channel remains open while the promise is incomplete, then complete
it successfully, run pending tasks, and assert the Channel closes and Session resources stop.

For an accepted response, fail the promise with a literal `IllegalStateException`, run pending
tasks, and assert Session `FAILED`, one Pipeline error, stopped components, closed Channel, and a
zero-sized SessionManager after `channelInactive`.

Use `java.lang.reflect.Proxy` to build one package-local `ChannelHandlerContext` whose
`channel()` returns an opened `EmbeddedChannel`, whose `writeAndFlush` throws a literal
`IllegalStateException("synchronous write failed")`, and whose `close()` closes that Channel.
Invoke package-accessible `channelRead0` directly with a valid handshake. Assert the exception
does not escape, Session becomes `FAILED`, Pipeline stops, and the Channel closes; then call
`manager.channelInactive(channel.id())` and assert the map is empty. This separately proves the
defensive synchronous catch rather than relying on Netty's normal conversion of outbound-handler
throws into failed promises.

- [ ] **Step 4: Add failing no-response and wrong-direction integration tests**

Build a production-order EmbeddedChannel pipeline with `PacketDecoder`, `PacketEncoder`, and the
handler. Feed a 24-byte Header with Version 2 and assert the Channel closes with no outbound
ByteBuf. Separately feed a decoded `HandshakeResponsePacket` into the handler-only channel and
assert it closes as a protocol direction error without emitting another response.

- [ ] **Step 5: Run handler tests and verify RED**

```powershell
.\gradlew.bat :desktop-app:test --tests "*AudioChannelHandlerTest" --rerun-tasks
```

Expected: accepted/rejected response assertions fail because the current handler ignores the
route result and writes no outbound packet.

- [ ] **Step 6: Implement deterministic, non-blocking response writes**

Add fields `LongSupplier timestampMicros` and `long nextOutboundSequence = 1`. The public
constructor delegates to:

```java
AudioChannelHandler(
        SessionManager sessionManager,
        LongSupplier timestampMicros
) {
    this.sessionManager = Objects.requireNonNull(sessionManager);
    this.timestampMicros = Objects.requireNonNull(timestampMicros);
}
```

The public constructor supplies
`() -> TimeUnit.NANOSECONDS.toMicros(System.nanoTime())`.

In `channelRead0`, obtain the route result. If it has a decision, create one response with
`nextOutboundSequence++`, the injected timestamp, request sequence, decision status, and literal
`PcmAudioFormat.DESKTOP_PCM` fields. Call `ctx.writeAndFlush(response)` exactly once.

For a rejection, attach `ChannelFutureListener.CLOSE`. For ACCEPTED, attach a listener that does
nothing on success; on failure it calls `sessionManager.fail(ctx.channel().id(), future.cause())`
and `ctx.close()`. Wrap response construction and `writeAndFlush` in `try/catch(Throwable)`;
report and close using the same calls without waiting.

- [ ] **Step 7: Run handler, Session, and server tests and verify GREEN**

```powershell
.\gradlew.bat :desktop-app:test --tests "*AudioChannelHandlerTest" --tests "*AudioSessionTest" --tests "*SessionManagerTest" --tests "*AudioServerTest" --rerun-tasks
```

Expected: selected tests pass; rejection close ordering is promise-driven with no sleep, accepted
write failure cleans the Session, and server lifecycle remains green.

- [ ] **Step 8: Commit Netty integration**

```powershell
git add desktop-app/src/main/java/io/audiobridge/desktop/handler/AudioChannelHandler.java desktop-app/src/test/java/io/audiobridge/desktop/handler/AudioChannelHandlerTest.java
git commit -m "feat(desktop): send handshake responses"
```

---

### Task 5: Protocol and Desktop documentation synchronization

**Files:**
- Modify: `docs/03-protocol/01-ProtocolSpecification.md`
- Modify: `docs/03-protocol/02-PacketStructure.md`
- Modify: `docs/03-protocol/03-SerializationDesign.md`
- Modify: `docs/03-protocol/04-ProtocolMessageDefinition.md`
- Modify: `docs/02-architecture/04-NetworkArchitecture.md`
- Modify: `docs/02-architecture/06-StateMachine.md`
- Modify: `docs/02-architecture/07-SequenceDiagram.md`
- Modify: `docs/04-desktop/03-DesktopClassDesign.md`
- Modify: `docs/04-desktop/05-AudioSessionAndBufferDesign.md`

**Interfaces:**
- Documents the exact `0x07` / 15-byte contract and fixed status values
- Documents strict no-response handling for malformed or unknown-version frames
- Documents response-before-close and Android wait-for-ACCEPTED requirements
- Does not claim the entire Protocol v1 is frozen

- [ ] **Step 1: Update the four protocol documents with literal tables**

Add `HANDSHAKE_RESPONSE (0x07)` as implemented and Desktop-to-Android. Add the exact offsets,
sizes, status values, complete frame length 39, strict version boundary, and golden-vector path.
Update every implemented-type and payload-length table from four to five models. Keep
DISCOVERY/DISCONNECT explicitly reserved.

- [ ] **Step 2: Update architecture and Desktop lifecycle documents**

Document this sequence exactly:

```text
HANDSHAKE decoded
  -> AudioSession decision
  -> ACCEPTED: READY + writeAndFlush + keep open
  -> rejection: FAILED + stop components + writeAndFlush + CLOSE listener
  -> channelInactive: remove Session + finish asynchronous Renderer cleanup
```

State that `AudioChannelHandler` owns only routing, response serialization inputs, and Channel
future listeners. It never waits, joins, or calls `PcmOutput`.

- [ ] **Step 3: Audit documentation consistency**

```powershell
Select-String -Path docs\03-protocol\*.md -Pattern "four message|four packet|not implemented|response status"
git diff --check
```

Expected: no statement still says HandshakeResponse is unimplemented; overall v1 remains draft
for Discovery, DISCONNECT, heartbeat acknowledgement/timeout, and reconnect semantics.

- [ ] **Step 4: Commit synchronized design documentation**

```powershell
git add docs/03-protocol docs/02-architecture/04-NetworkArchitecture.md docs/02-architecture/06-StateMachine.md docs/02-architecture/07-SequenceDiagram.md docs/04-desktop/03-DesktopClassDesign.md docs/04-desktop/05-AudioSessionAndBufferDesign.md
git commit -m "docs(protocol): document handshake response flow"
```

---

### Task 6: Full verification and CurrentStatus handoff

**Files:**
- Modify: `docs/00-project/01-CurrentStatus.md`

**Interfaces:**
- Records the actual branch, merged base, five implemented packet types, response policy, test
  counts, commands, remaining risks, and next milestone

- [ ] **Step 1: Run focused protocol and Desktop handshake suites**

```powershell
.\gradlew.bat :protocol:test --tests "*PacketCodecTest" --tests "*PacketDecoderValidationTest" --tests "*HandshakeGoldenVectorTest" --rerun-tasks
.\gradlew.bat :desktop-app:test --tests "*AudioSessionTest" --tests "*SessionManagerTest" --tests "*AudioChannelHandlerTest" --tests "*AudioServerTest" --rerun-tasks
```

Expected: every focused test passes with zero failures, errors, or skips.

- [ ] **Step 2: Run the three required fresh validations**

```powershell
.\gradlew.bat clean build --rerun-tasks
.\gradlew.bat :protocol:test --rerun-tasks
.\gradlew.bat :desktop-app:test --rerun-tasks
```

Expected: all commands exit 0. Read JUnit XML under each module's
`build/test-results/test/TEST-*.xml` and record literal suite/test/failure/error/skip totals.

- [ ] **Step 3: Perform source and Wire scope audits**

```powershell
git diff --check
git diff --stat develop...HEAD
git diff develop...HEAD -- protocol/src/main docs/03-protocol
git status --short --branch
```

Expected: no whitespace errors, no unrelated module changes, no dependency additions, no changes
to existing Wire field order, and only intended feature/document files are modified.

- [ ] **Step 4: Update CurrentStatus using observed results**

Replace the M6 branch/base header with `feature/handshake-response` based on `b3cadd5`. Record:

- five implemented packet models;
- exact response statuses and response-before-close behavior;
- golden-vector location and byte-level compatibility result;
- actual JUnit counts from Step 2;
- the exact commands executed;
- remaining risks: overall Protocol v1 draft status, missing Android handshake timeout, missing
  DISCONNECT/heartbeat ACK, no WASAPI output, and no real end-to-end latency measurement;
- next recommendation: WASAPI/JNA `PcmOutput` backend after the handshake contract is merged.

Do not copy expected counts from this plan; only use the generated XML totals.

- [ ] **Step 5: Re-run documentation checks and commit status**

```powershell
git diff --check
git status --short
git add docs/00-project/01-CurrentStatus.md
git commit -m "docs(project): update handshake response status"
```

- [ ] **Step 6: Verify the committed branch is clean**

```powershell
git status --short --branch
git log --oneline --decorate -8
```

Expected: clean `feature/handshake-response`; do not push, merge, or delete the branch without
explicit user approval.
