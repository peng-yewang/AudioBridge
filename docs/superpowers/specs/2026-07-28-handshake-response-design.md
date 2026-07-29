# AudioBridge M7 Handshake Response Design

> Date: 2026-07-28
> Base: `develop` at `b3cadd5`
> Target branch: `feature/handshake-response`
> Scope: Desktop and shared protocol only

## Goal

Define and implement a bounded, language-neutral response to the existing Android-to-Desktop
handshake request. A future Android sender must be able to distinguish an accepted PCM format
from a semantic rejection before it sends AUDIO. This milestone establishes the Wire v1
handshake contract without implementing Android, WASAPI, JavaFX, UDP Discovery, DISCONNECT,
heartbeat acknowledgement, or a general request/response framework.

## Existing Constraints

- The common frame remains a 24-byte big-endian header followed by exactly `payloadLength`
  payload bytes.
- Wire Magic remains `0xAB55` and Wire Version remains `1`.
- The existing `HANDSHAKE (0x02)` request remains exactly six bytes:
  `sampleRate:i32 | channels:u8 | bitDepth:u8`.
- Desktop accepts only PCM 48000 Hz, two channels, signed 16-bit little-endian samples.
- Decoder framing errors are fatal because the stream has no safe resynchronization marker.
- Network handlers must not block, wait for renderer termination, or access an audio device.
- No existing packet field or packet type value is repurposed.

## Wire Contract

### Message Type and Direction

Add `HANDSHAKE_RESPONSE` with packet type value `0x07`.

- `HANDSHAKE (0x02)` is valid from Android to Desktop.
- `HANDSHAKE_RESPONSE (0x07)` is valid from Desktop to Android.
- The shared codec can encode and decode either model, but the Desktop session layer rejects an
  inbound `HANDSHAKE_RESPONSE` as a direction error and closes the connection.
- Reserved `DISCOVERY (0x01)` and `DISCONNECT (0x06)` remain unimplemented.

### Fixed Payload

The response payload is exactly 15 bytes:

| Offset | Size | Field | Meaning |
|---:|---:|---|---|
| 0 | 8 | `requestSequence` | Unsigned bit pattern of the request Header sequence |
| 8 | 1 | `status` | Fixed `HandshakeResponseStatus` value |
| 9 | 4 | `serverSampleRate` | Desktop-supported sample rate, currently 48000 |
| 13 | 1 | `serverChannels` | Desktop-supported channel count, currently 2 |
| 14 | 1 | `serverBitDepth` | Desktop-supported bit depth, currently 16 |

All metadata integers use the existing big-endian Wire order. The complete response frame is
39 bytes: 24 bytes of Header plus 15 bytes of payload.

The server format fields always contain Desktop's supported format, including rejection
responses. They never use zero as an implicit unknown value. For `ACCEPTED`, the server format
is also the selected format. For `UNSUPPORTED_AUDIO_FORMAT`, it tells the sender which fixed
format was required.

### Status Values

| Value | Name | Meaning and connection policy |
|---:|---|---|
| `0x00` | `ACCEPTED` | Session is READY; keep the connection open |
| `0x01` | `UNSUPPORTED_AUDIO_FORMAT` | Decoded request format is unsupported; close after response write |
| `0x02` | `INVALID_STATE` | A duplicate or otherwise state-invalid handshake was received; close after response write |
| `0x03` | `SERVER_ERROR` | Pipeline or Renderer could not start; close after response write |

Unknown status values are malformed payloads and produce `CorruptedFrameException`. Response
payloads contain no UTF-8 diagnostic text. Desktop keeps detailed reasons in local logs and the
existing Session failure metrics.

### Header Sequence and Timestamp

Each `AudioChannelHandler` owns a Desktop outbound sequence counter confined to its Netty
EventLoop. The first response sequence is 1 and each later outbound packet increments it. No
lock or atomic operation is required while all access remains on that EventLoop.

`requestSequence` explicitly correlates the response with the request, so the response Header
sequence remains sender-assigned. The response Header timestamp is an injected monotonic
microsecond value. Production derives it from `System.nanoTime()`; tests inject literals.
Timestamps compare ordering or elapsed time only within one sender and must never be compared as
absolute time across Android and Desktop.

### Strict Version Boundary

Invalid Magic, an unsupported common Header version, unknown types, negative or oversized
lengths, and malformed message payloads remain Decoder errors. Desktop closes immediately and
does not promise a response for input that cannot be trusted as a Wire v1 frame.

`UNSUPPORTED_AUDIO_FORMAT` is therefore a semantic response to a structurally valid Wire v1
request. There is intentionally no `UNSUPPORTED_VERSION` response in this message. Supporting
cross-version negotiation later requires an explicitly version-stable preface or a separately
designed negotiation envelope; the v1 Decoder will not guess how to parse a future version.

## Protocol Module Design

Add an immutable `HandshakeResponsePacket` and `HandshakeResponseStatus` enum. Construction
requires a non-null status and creates a `PacketHeader` with type `HANDSHAKE_RESPONSE` and
payload length 15.

`PacketEncoder` derives 15 bytes for the new packet, verifies the declared length, and writes
the five payload fields in order. `PacketDecoder` accepts `0x07`, requires exactly 15 payload
bytes, validates the status byte, consumes the full slice, and constructs the response model.
Existing AUDIO, HANDSHAKE, HEARTBEAT, and CONTROL byte layouts remain unchanged.

## Desktop Session Design

### Routing Result

`SessionManager.route(ChannelId, Packet)` returns a small `SessionRouteResult` rather than
`void`:

- non-handshake routes return a singleton `NO_RESPONSE`, avoiding a new allocation on the AUDIO
  hot path;
- handshake routes return one immutable `HandshakeDecision` containing the request sequence,
  response status, and `closeAfterWrite` policy.

The decision is a Desktop domain result. It does not perform Netty writes and does not expose a
mutable Session state setter.

### Handshake State Behavior

`AudioSession.onHandshake()` records the request and returns the decision:

1. In `CONNECTED`, transition to `NEGOTIATING`.
2. If any requested PCM field differs from 48000/2/16, record a protocol failure, transition to
   `FAILED`, stop components idempotently, and return `UNSUPPORTED_AUDIO_FORMAT` with
   `closeAfterWrite=true`.
3. Start Pipeline and Renderer. If either start fails, record a Pipeline failure, transition to
   `FAILED`, stop components idempotently, and return `SERVER_ERROR` with
   `closeAfterWrite=true`.
4. If both start successfully, transition to `READY` and return `ACCEPTED` with
   `closeAfterWrite=false`.
5. A handshake in any state other than `CONNECTED` records a protocol failure, transitions a
   live Session to `FAILED`, stops components idempotently, and returns `INVALID_STATE` with
   `closeAfterWrite=true`.

Expected semantic handshake rejection is represented by a decision rather than using exception
text as a status discriminator. Decoder errors and unrelated unexpected exceptions continue
through the existing exception and fail-safe cleanup paths.

### Netty Write and Close Policy

`AudioChannelHandler` maps a `HandshakeDecision` to `HandshakeResponsePacket` using its next
outbound sequence, injected timestamp source, the request sequence, and
`PcmAudioFormat.DESKTOP_PCM`.

- For `ACCEPTED`, call `writeAndFlush` and keep the connection open. A failed write is reported
  through `SessionManager.fail`, then the Channel is closed.
- For a rejection, call `writeAndFlush` and attach a close listener so the Channel closes only
  after Netty completes the write attempt.
- If packet construction or `writeAndFlush` throws synchronously, report the failure and close
  through the existing fail-safe path.
- No handler waits for a Channel future or Renderer termination.
- `channelInactive` remains the owner of final map removal and Session resource cleanup.

An accepted Session reaches local `READY` before the response is queued. TCP preserves the
response-before-later-Desktop-write ordering. A conforming Android sender waits for `ACCEPTED`
before sending AUDIO. AUDIO received before handshake acceptance remains a protocol error.

## Golden Vectors

Add `protocol/src/test/resources/golden/handshake-v1.properties` using portable
`name=UPPERCASE_HEX` entries with no JSON dependency. It contains complete frames for:

- one valid HANDSHAKE request;
- `ACCEPTED`;
- `UNSUPPORTED_AUDIO_FORMAT`;
- `INVALID_STATE`;
- `SERVER_ERROR`.

The vectors use fixed non-zero sequence and timestamp values so byte order and
`requestSequence` correlation are observable. Protocol tests load each literal HEX frame,
decode and assert every field, then independently construct the expected packet and require its
encoded bytes to equal the same literal. Future Kotlin tests can load the same properties format.

## Test Strategy

### Protocol Tests

- Round-trip every response status through real Netty Encoder and Decoder pipelines.
- Assert the 15-byte payload and 39-byte complete frame lengths.
- Reject 14-byte and 16-byte response payloads.
- Reject every unknown response status value.
- Include the response in half-packet and sticky-packet cases.
- Reject a declared/derived response length mismatch in Encoder tests.
- Verify all golden vectors in both decode and encode directions.
- Re-run existing tests to prove all four existing packet encodings are unchanged.

### Desktop Tests

- A valid handshake emits exactly one correlated `ACCEPTED`, leaves the Session `READY`, and
  leaves the Channel open.
- A format mismatch emits `UNSUPPORTED_AUDIO_FORMAT` with the server format and closes only
  after the response write completes.
- A duplicate handshake emits `INVALID_STATE`, stops Session components, and closes after write.
- Pipeline or Renderer start failure emits `SERVER_ERROR` without leaking the local exception
  over the Wire.
- An accepted-response write failure marks the Session failed and releases its resources.
- A synchronously thrown outbound write failure follows the same cleanup policy.
- The first and second response Header sequences are deterministic and request correlation is
  exact.
- An inbound `HANDSHAKE_RESPONSE` is a direction error and closes the Desktop connection.
- Invalid Magic, unsupported Header version, and malformed handshake payload produce no
  response.
- AUDIO remains rejected until a handshake has been accepted and still triggers
  `READY -> STREAMING` on its first valid packet.

Tests that verify close-after-write use a controllable outbound future with a bounded timeout;
they do not rely on sleeps. Every production behavior change follows a visible RED/GREEN TDD
cycle.

## Documentation Changes

Update all four files under `docs/03-protocol` with the new type, fixed layout, direction,
status values, validation, and compatibility rules. Update Desktop class/state documentation and
`docs/00-project/01-CurrentStatus.md` with the implemented behavior and fresh verification.

The Wire v1 handshake request/response subset becomes the baseline for Android development after
this milestone. The overall AudioBridge Protocol v1 remains draft because Discovery,
DISCONNECT, heartbeat acknowledgement/timeout, and reconnection semantics are not frozen.

Pre-M7 Desktop versions do not emit `HANDSHAKE_RESPONSE`. A future Android sender must wait for
`ACCEPTED` before sending AUDIO and must implement a bounded handshake timeout so an old or
unresponsive Desktop cannot hold it indefinitely. That Android timeout is documented here but is
not implemented in M7.

## Validation

Run on Windows PowerShell:

```powershell
.\gradlew.bat clean build --rerun-tasks
.\gradlew.bat :protocol:test --rerun-tasks
.\gradlew.bat :desktop-app:test --rerun-tasks
git diff --check
```

Also run focused protocol golden-vector and Desktop handshake integration tests during their TDD
cycles.

## Acceptance Criteria

- Existing packet encodings are byte-for-byte unchanged.
- Every structurally valid HANDSHAKE receives exactly one HandshakeResponse attempt.
- Android can distinguish accepted format, unsupported format, invalid state, and server error
  using fixed codes.
- Rejections attempt to flush before close without blocking the EventLoop.
- The AUDIO hot path gains no per-packet route-result allocation.
- All protocol, Desktop, and full clean-build tests pass.
- Protocol, architecture, Desktop, and CurrentStatus documentation agree with implementation.
- No Android, JavaFX, JNA, WASAPI, UDP Discovery, DISCONNECT, or general ACK implementation is
  added.
