# AudioBridge Audio Pipeline

> Desktop Audio Core status: receive pipeline implemented
> Last updated: 2026-07-28

## 1. Current scope

The implemented pipeline covers decoded Desktop PCM reception and bounded
buffering only:

```text
PacketDecoder -> AudioSession -> AudioPipeline -> PcmRingBuffer
```

Android capture, a jitter buffer, a renderer, JNA, and WASAPI are not part of
this phase.

## 2. Accepted format

The current Desktop accepts exactly one format:

| Property | Value |
|---|---:|
| Encoding | PCM |
| Sample rate | 48000 Hz |
| Channels | 2 |
| Sample format | signed 16-bit integer |
| Byte order | little-endian |
| Sample-frame size | 4 bytes |

The earlier draft list of 44100/48000/96000 Hz described possible future
capabilities, not current support. There is no resampler or format converter.

For a 20 ms packet, the expected PCM size is 3840 bytes:

```text
48000 samples/s * 0.020 s * 2 channels * 2 bytes = 3840 bytes
```

## 3. PcmAudioFormat

`PcmAudioFormat` is immutable and validates positive sample rate, channels,
whole-byte bit depth, byte order, and frame-size arithmetic. The supported
Desktop constant derives its four-byte frame size from `channels * bitDepth / 8`.

Wire v1 does not carry encoding, signedness, or byte order fields. In the
current draft protocol they are fixed PCM/signed/little-endian constraints.

## 4. AudioPipeline lifecycle

```java
void start();
void accept(AudioPacket packet);
int read(byte[] destination, int offset, int length);
void stop();
void reset();
AudioPipelineMetrics metrics();
```

- `start` and `stop` are idempotent.
- `accept` is valid only while running.
- `accept` validates sample rate, channels, the configured 16-bit format, and
  PCM sample-frame alignment before changing the buffer.
- `read` returns only bytes copied and never generates silence.
- `reset` stops the pipeline, clears the buffer and metrics, and clears last
  sequence/timestamp state.
- The pipeline has no Netty, JavaFX, JNA, or WASAPI dependency.

`accept` takes the shared side of a non-fair lifecycle lock with `tryLock`, so
the packet path never waits for `start`, `stop`, or `reset`. Lifecycle methods
take the exclusive side and return only after any accepted write that entered
earlier has finished. Consequently `stop/reset` cannot return before a late
packet write or metric update. In the current Session integration all producer
lifecycle events are additionally serialized by the Channel EventLoop.

## 5. Fixed-capacity ring buffer

`PcmRingBuffer` owns a constructor-allocated `byte[]`. Capacity, offsets, and
lengths are sample-frame aligned. Wraparound uses at most two array copies.

Normal producer and consumer paths use a non-fair `ReentrantLock.tryLock`:

- Producer contention discards the complete incoming write and increments
  `contentionDroppedBytes`.
- Consumer contention returns zero and increments `underflowCount`.
- Overflow drops the oldest complete sample frames to preserve low latency.
- An input larger than capacity retains only its newest aligned suffix.
- Underflow returns available complete frames; the future renderer fills the
  rest with silence.

Metrics expose capacity, current occupancy, written/read bytes, overflow count,
overflow-dropped bytes, contention-dropped bytes, underflow count, and high
watermark.

The default per-session capacity is 19200 bytes, equal to 100 ms at the fixed
format. This is a bounded safety baseline, not a final latency-tuning result.

## 6. Future work

Before playback is complete the project still needs a renderer contract,
startup prebuffer policy, jitter strategy, WASAPI integration, real-device
latency measurements, and long-duration contention/GC benchmarks. A lock-free
buffer is not planned unless those measurements show the current short
critical sections are a real bottleneck.
