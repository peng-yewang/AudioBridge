# AudioBridge Audio Pipeline

> Simulated Renderer status: implemented
> Last updated: 2026-07-28

## 1. Current scope

The implemented Desktop receive and simulated render path is:

```text
PacketDecoder -> AudioSession -> AudioPipeline -> PcmRingBuffer
                                                -> SimulatedAudioRenderer
                                                -> PcmOutput
```

The Renderer validates buffering, timing, silence, and lifecycle behavior. Its
default `DiscardingPcmOutput` consumes complete periods without playing them.
Android capture, JNA, WASAPI, real-device playback, and listening tests are not
implemented.

## 2. Accepted format and sizing

The current Desktop accepts exactly one format:

| Property | Value |
|---|---:|
| Encoding | PCM |
| Sample rate | 48000 Hz |
| Channels | 2 |
| Sample format | signed 16-bit integer |
| Byte order | little-endian |
| Sample-frame size | 4 bytes |

At this format:

- A 10 ms Renderer period is 480 frames / 1920 bytes.
- The stable 60 ms prebuffer is 2880 frames / 11520 bytes.
- The fixed 100 ms RingBuffer is 4800 frames / 19200 bytes.
- A 20 ms network packet normally carries 3840 PCM bytes.

There is no resampler or format converter. Wire v1 does not carry encoding,
signedness, or byte-order fields; in the current draft they are fixed
PCM/signed/little-endian constraints.

## 3. AudioPipeline contract

```java
void start();
void accept(AudioPacket packet);
int read(byte[] destination, int offset, int length);
void stop();
void reset();
AudioPipelineMetrics metrics();
```

- `start` and `stop` are idempotent.
- `accept` is valid only while running and validates packet format and
  sample-frame alignment before changing the buffer.
- `read` is non-waiting and returns only the number of bytes copied.
- `read` never creates silence; Renderer owns zero-fill policy.
- `reset` stops the Pipeline, clears the buffer/metrics, and clears sequence and
  timestamp state.
- Non-allocating `format()`, `capacityBytes()`, and `bufferedBytes()` accessors
  support the Renderer hot path.
- The Pipeline has no Netty, JavaFX, JNA, WASAPI, or device dependency.

`accept` takes the shared side of a non-fair lifecycle lock with `tryLock`, so
the packet path never waits for lifecycle work. `start`, `stop`, and `reset`
take the exclusive side at lifecycle boundaries. Session producer lifecycle
events remain serialized by the owning Channel EventLoop.

## 4. Fixed-capacity RingBuffer

`PcmRingBuffer` owns one constructor-allocated `byte[]`. Capacity, offsets, and
lengths are sample-frame aligned; wraparound uses at most two array copies.
Normal producer and consumer calls use non-fair `ReentrantLock.tryLock`:

- Producer contention discards the complete incoming write.
- Consumer contention returns zero, which the Renderer treats as missing PCM.
- Overflow drops the oldest complete sample frames to preserve bounded latency.
- Input larger than capacity retains only its newest aligned suffix.
- Underflow returns available complete frames and never fabricates bytes.

The capacity cannot grow beyond 19200 bytes. Ring metrics expose capacity,
occupancy, written/read bytes, overflow count/bytes, contention-dropped bytes,
underflow count, and high watermark.

## 5. Renderer behavior

After the Session accepts its first legal handshake, it starts the Pipeline and
one dedicated Renderer thread. The default Renderer operates as follows:

1. Enter `PREBUFFERING` and emit full silent periods without consuming PCM
   until occupancy reaches 11520 bytes.
2. Enter `RUNNING` and request exactly 1920 bytes every 10 ms.
3. If the read is short, zero-fill the suffix and count underflow/silence.
4. With stable rebuffering enabled, return to `PREBUFFERING` after that short
   read.
5. On stop, wake and terminate asynchronously; never join on the EventLoop.

`PcmRenderCycle` allocates one reusable period buffer in its constructor.
Normal cycles do not allocate a temporary PCM array and always call
`PcmOutput.write` with one complete period. `PcmOutput` is the isolation
boundary for a future WASAPI implementation.

The timing loop uses absolute monotonic deadlines. On-time operation advances
by one nominal period; lateness of at least one period reanchors at
`now + period`, so there is no burst catch-up. Optional jitter is applied only
to waiting and does not alter PCM cadence or byte counts.

## 6. Metrics and validation profiles

Renderer metrics expose state/thread liveness, render/prebuffer cycle counts,
requested/read/silence bytes, underflow/rebuffer counts, deadline misses and
maximum lateness, current/minimum/maximum/average buffer occupancy, start/stop
timestamps, and failure reason. Session metrics include the Renderer snapshot;
Pipeline/Ring metrics remain independently available.

Two profiles cover different risks:

- The default deterministic short profile coordinates one producer and one real
  Renderer thread, processes more than 100000 patterned frames, verifies frame
  alignment/checksums/order, and reconciles permitted gaps with bounded drop
  metrics. It uses injected timing and is suitable for normal tests.
- `desktopExtendedTest` is separately tagged and excluded from normal tests. It
  uses production `System.nanoTime`, production parking, real cadence, seeded
  0..500000 ns wait jitter, fixed heap samples, and bounded cleanup. Its default
  duration is 30 minutes; Task 6 validates it with a one-minute override.

These are simulated/bounded engineering checks. They do not validate a real
audio device, listening quality, end-to-end latency, or long-term memory safety.

## 7. Future work

The next playback step is an isolated WASAPI `PcmOutput` backend with real
device-period, latency, glitch, and listening measurements. A lock-free buffer
is not planned unless profiling shows the current short critical sections are
a real bottleneck.
