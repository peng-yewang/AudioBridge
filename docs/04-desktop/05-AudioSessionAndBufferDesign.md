# Desktop Audio Session and Buffer Design

> Status: Implemented
> Phase: Desktop Audio Core
> Wire version: `1` (not frozen)
> Last updated: 2026-07-28

## 1. Scope

This phase adds the Desktop session state machine, bounded PCM receive pipeline,
and the Desktop-to-Android `HANDSHAKE_RESPONSE` message. It does not add JavaFX,
JNA, WASAPI, Android capture, UDP discovery, or a jitter buffer.

The network layer routes decoded packets only. It never performs audio-device
operations, and the future audio renderer consumes PCM through the bounded
ring buffer rather than through Netty.

## 2. Implemented handshake contract

`HANDSHAKE` remains an Android-to-Desktop request with the existing six-byte
payload:

```text
sampleRate:i32 | channels:u8 | bitDepth:u8
```

The Desktop validates the common header protocol version and accepts only:

| Property | Required value |
|---|---:|
| Encoding | PCM |
| Sample rate | 48000 Hz |
| Channels | 2 |
| Sample format | signed 16-bit integer |
| Byte order | little-endian |
| Sample-frame size | 4 bytes |

Encoding, signedness, and byte order are fixed Wire v1 constraints. They are
not new handshake fields in this phase.

Every decoded version-1 handshake receives one Desktop-to-Android
`HANDSHAKE_RESPONSE (0x07)`: 15 payload bytes and a 39-byte complete frame.
Its fields are request sequence (8 bytes), status (1 byte), `48000` sample rate
(4 bytes), 2 channels (1 byte), and 16-bit depth (1 byte). Statuses are
`0x00` ACCEPTED, `0x01` UNSUPPORTED_AUDIO_FORMAT, `0x02` INVALID_STATE, and
`0x03` SERVER_ERROR.

On acceptance, the Desktop starts the session pipeline and renderer, enters
`READY`, `writeAndFlush`es `ACCEPTED`, and keeps the channel open. Android must
wait for `ACCEPTED` before AUDIO. On rejection, it records the reason, enters
`FAILED`, stops components, flushes the response, and closes through the write
future listener. The first valid AUDIO changes `READY` to `STREAMING`; AUDIO
before successful acceptance is a protocol error. Malformed or unknown-version
frames are rejected by the decoder, close with no response, and never become a
session decision.

## 3. Session ownership and state machine

`SessionManager` owns a concurrent `ChannelId -> AudioSession` mapping. A
session is created by `channelActive`; external code can observe its state but
cannot assign it. All state mutation is centralized inside `AudioSession` and
is caused by explicit events.

```mermaid
stateDiagram-v2
    [*] --> CONNECTED: channelActive
    CONNECTED --> NEGOTIATING: HANDSHAKE_RECEIVED
    NEGOTIATING --> READY: HANDSHAKE_ACCEPTED
    READY --> STREAMING: first valid AUDIO_RECEIVED
    CONNECTED --> FAILED: PROTOCOL_ERROR / PIPELINE_ERROR
    NEGOTIATING --> FAILED: PROTOCOL_ERROR / PIPELINE_ERROR
    READY --> FAILED: PROTOCOL_ERROR / PIPELINE_ERROR
    STREAMING --> FAILED: PROTOCOL_ERROR / PIPELINE_ERROR
    CONNECTED --> CLOSING: CLOSE_REQUESTED / CHANNEL_INACTIVE
    NEGOTIATING --> CLOSING: CLOSE_REQUESTED / CHANNEL_INACTIVE
    READY --> CLOSING: CLOSE_REQUESTED / CHANNEL_INACTIVE
    STREAMING --> CLOSING: CLOSE_REQUESTED / CHANNEL_INACTIVE
    CLOSING --> CLOSED: CHANNEL_INACTIVE
```

The implementation recognizes at least these events:

- `HANDSHAKE_RECEIVED`
- `HANDSHAKE_ACCEPTED`
- `AUDIO_RECEIVED`
- `CLOSE_REQUESTED`
- `CHANNEL_INACTIVE`
- `PROTOCOL_ERROR`
- `PIPELINE_ERROR`

Rules:

- A duplicate handshake is a protocol error.
- Audio is accepted only in `READY` or `STREAMING`.
- A legal but currently unsupported `CONTROL` packet in `READY` or
  `STREAMING` is counted, logged as a warning, and ignored.
- A `CONTROL` packet in an illegal session state is a protocol error. Malformed
  control payloads are rejected earlier by the protocol decoder.
- Heartbeats update last-activity time for a live session.
- Normal channel inactivity ends in `CLOSED`. Protocol or pipeline failures
  end in `FAILED`.
- `CLOSED` and `FAILED` are terminal, release the pipeline, and make repeated
  cleanup harmless.

`SessionMetrics` is exposed as an immutable snapshot and includes state,
activity timestamps, packet counters, ignored-control count, error counters,
failure reason, and the current pipeline metrics.

## 4. PCM format model

`PcmAudioFormat` is an immutable value. It validates its constructor arguments
and derives `frameSizeBytes` as:

```text
channels * bitDepth / 8
```

The Desktop-supported constant is PCM 48000 Hz, two channels, signed 16-bit,
little-endian, with a four-byte sample frame. `AudioPipeline` is configured
with this value and has no Netty, UI, or native-audio dependency.

## 5. Bounded PCM ring buffer

The ring buffer owns one fixed `byte[]` allocated by its constructor. Capacity,
source offsets, destination offsets, and operation lengths must all be aligned
to the configured sample-frame size.

A non-fair `ReentrantLock` protects read/write indices and the buffered-byte
count. Normal producer and consumer operations use `tryLock` only:

- If the consumer cannot acquire the lock, `read` returns zero. The future
  renderer is responsible for writing silence to its own output buffer.
- If the producer cannot acquire the lock, the complete input is discarded and
  charged to `contentionDroppedBytes`.
- Neither path waits for data or lock ownership, and neither allocates a
  temporary `byte[]`.

Within the lock, reads and writes use at most two `System.arraycopy` calls to
support wraparound. Overflow discards the oldest complete sample frames. If a
single input is larger than capacity, only its newest capacity-sized aligned
suffix is retained. The discarded prefix and any displaced buffered bytes are
charged to overflow metrics.

`clear/reset` is an idempotent lifecycle operation. It runs only after the
pipeline has stopped and resets indices, buffered data visibility, counters,
and the high-water mark. It is not part of the render callback path.

The immutable ring-buffer metric snapshot contains:

- `capacityBytes`
- `bufferedBytes`
- `totalWrittenBytes`
- `totalReadBytes`
- `overflowCount`
- `overflowDroppedBytes`
- `contentionDroppedBytes`
- `underflowCount`
- `highWatermarkBytes`

`totalWrittenBytes` counts bytes actually copied from successful write calls.
It excludes the oversized input prefix and complete writes dropped because of
lock contention. `underflowCount` increments when a read returns fewer bytes
than requested, including a zero-byte result caused by lock contention.

## 6. Audio pipeline lifecycle

`AudioPipeline` provides:

```java
void start();
void accept(AudioPacket packet);
int read(byte[] destination, int offset, int length);
void stop();
void reset();
AudioPipelineMetrics metrics();
```

`start` and `stop` are idempotent. `accept` rejects packets while not running,
sample-rate/channel mismatches, unsupported configured bit depth, and PCM data
whose length is not sample-frame aligned. Validation happens before the ring
buffer is changed. `read` never waits and returns only bytes actually copied.

`reset` stops the pipeline, clears the ring buffer, and resets accepted/rejected
packet counts plus last sequence/timestamp state. It does not generate silence.

The packet path takes the shared side of a non-fair lifecycle lock with
`tryLock`; it rejects rather than waits while a lifecycle change is active.
`start`, `stop`, and `reset` take the exclusive side. This guarantees that a
completed `stop/reset` cannot be followed by a write or metric update that
entered earlier. Current Session integration also serializes producer-side
lifecycle events on the Channel EventLoop.

## 7. Netty integration

`AudioChannelHandler` remains a packet router:

| Input | Destination |
|---|---|
| `HANDSHAKE` | Current `AudioSession` |
| `HANDSHAKE_RESPONSE` | Rejected from client direction; protocol failure |
| `AUDIO` | Current `AudioSession`, then its `AudioPipeline` |
| `HEARTBEAT` | Session activity tracking |
| `CONTROL` | Session state validation and unsupported-control policy |
| `channelInactive` | Remove and close the session |
| `exceptionCaught` | Mark the session failed, clean it up, close the channel |

The Netty EventLoop performs no blocking I/O, hot-path lock waits, renderer
calls, `PcmOutput` calls, or audio-device access. `AudioChannelHandler` owns
only routing, response serialization inputs, and Channel future listeners; it
never waits or joins. Normal ring-buffer and pipeline accepts use
`tryLock`; lifecycle cleanup is idempotent. `SessionManager.closeAll` enqueues
state transitions on each owning Channel EventLoop and returns a non-blocking
aggregate future. Only the application shutdown boundary waits for that future
before terminating Netty worker threads.

## 8. Verification strategy

Unit tests cover format validation, state transitions, illegal packet order,
duplicate handshake, unsupported controls, lifecycle cleanup, ordered async
multi-session shutdown, buffer wraparound, overflow, underflow, alignment,
contention accounting, reset/accept concurrency, and pipeline validation.

The SPSC concurrency test processes at least 100,000 patterned sample frames.
It permits frames explicitly lost to overflow or contention but rejects
misalignment, partial frames, torn frame patterns, deadlock, or data corruption.
A finite timeout prevents a failed concurrency test from hanging the build.

The protocol codec round-trip suite, including canonical handshake-response
golden vectors, remains the compatibility gate for this phase.
