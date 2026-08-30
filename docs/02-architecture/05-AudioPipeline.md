# AudioBridge Audio Pipeline

> Desktop WASAPI Renderer and Android Sender Core status: implemented
> Last updated: 2026-08-13

## 1. Implemented paths

The complete implemented direction is:

```text
eligible Android playback -> AudioRecord -> four-slot PCM pool
  -> TCP/Wire AUDIO -> Netty Desktop session -> PcmRingBuffer -> WASAPI endpoint
```

The public Desktop application uses the production path:

```text
PacketDecoder -> AudioSession -> AudioPipeline -> PcmRingBuffer
                                                -> WasapiAudioRenderer
                                                -> JnaWasapiStream
                                                -> default Windows endpoint
```

Ordinary tests and explicit lower-level compositions can inject the simulated
path:

```text
AudioPipeline -> PcmRingBuffer -> SimulatedAudioRenderer -> PcmOutput
```

`PcmOutput`/`DiscardingPcmOutput` are simulation-only. Production WASAPI owns a
`WasapiStream` directly and does not adapt native playback through `PcmOutput`.

## 2. Fixed format and sizing

Desktop accepts exactly PCM 48000 Hz, stereo, signed 16-bit little-endian:

| Property | Value |
|---|---:|
| Frame size | 4 bytes |
| Nominal 10 ms frames/bytes | 480 / 1920 |
| Stable prebuffer | 2880 frames / 11520 bytes / 60 ms |
| RingBuffer capacity | 4800 frames / 19200 bytes / 100 ms |
| Typical 20 ms wire PCM payload | 3840 bytes |
| Android sender pool | 4 slots / 15360 PCM bytes / 80 ms nominal capacity |
| Complete normal Android AUDIO frame | 3875 bytes |

Wire v1 does not carry encoding, signedness, or byte order; they are fixed by
the current protocol contract. There is no resampler or format converter. The
60 ms prebuffer means current implementation evidence cannot support a target
end-to-end latency below 50 ms.

The Android sender policy is exact 20 ms cadence: 960 stereo sample frames,
3,840 PCM bytes, `frameDuration=20` milliseconds. This is sender/session policy,
not a structural restriction imposed by the shared `PacketCodec` on every
possible Wire AUDIO packet.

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
- `accept` is valid only while running and enforces current Desktop session
  policy before changing the buffer: 48,000 Hz, two channels,
  `frameDuration=20`, and exactly 3,840 PCM bytes.
- `read` is non-waiting and copies only available aligned bytes; it never
  creates silence.
- Renderer-side `PcmBufferFiller` owns prebuffer, zero-fill, underflow, and
  rebuffer policy.
- `reset` stops the Pipeline, clears the buffer/metrics, and clears sequence and
  timestamp state.
- The Pipeline has no Netty, JavaFX, JNA, COM, WASAPI, or device dependency.

Packet acceptance uses a non-waiting shared lifecycle lock. Lifecycle changes
use the exclusive side only at start/stop/reset boundaries.

`AudioSession` maps these canonical cadence/length rejections to protocol
failure. It does not count the packet or enter STREAMING, and the Netty handler
closes the client through the existing session abort path. Structural decoding
still permits other internally consistent AUDIO lengths so the shared codec
does not silently narrow the draft Wire schema.

## 4. Fixed-capacity RingBuffer

`PcmRingBuffer` owns one constructor-allocated array. Capacity, offsets, and
lengths are sample-frame aligned; wraparound uses at most two array copies.
Both producer and consumer use a non-fair `ReentrantLock.tryLock`:

- producer contention discards the complete incoming write;
- consumer contention returns zero;
- overflow drops oldest complete frames to preserve bounded latency;
- input larger than capacity retains only its newest aligned suffix;
- underflow returns available frames and never fabricates PCM.

The RingBuffer cannot grow beyond 19200 bytes. Metrics expose occupancy,
written/read bytes, overflow, contention drop, underflow, and high watermark.

## 5. Production WASAPI fill behavior

After a legal handshake, the dedicated renderer opens the default
`eRender`/`eMultimedia` endpoint as an event-driven shared `IAudioClient3`
stream using its default shared engine period. The endpoint-reported period and
buffer sizes, rather than the simulated 10 ms cadence, determine event writes.

On each render event:

1. query current endpoint padding and derive writable frames;
2. leave buffered PCM untouched and prepare silence until occupancy reaches
   2880 frames;
3. while running, request exactly the writable byte count from the Pipeline;
4. zero-fill any unread suffix and mark the range entirely silent only if no PCM
   bytes were read;
5. after a short read, return to prebuffering under stable policy;
6. copy non-silent bytes to the native buffer and always pair `GetBuffer` with
   `ReleaseBuffer`.

After `open()` returns the endpoint size, `WasapiAudioRenderer` allocates the
sole endpoint-sized PCM fill array and reuses it for the renderer lifetime.
`JnaWasapiStream` owns no PCM scratch array. The production event loop does not
allocate a new PCM array, log, call the network, or block for PCM per cycle.
Its project-controlled native call containers and pointer views are also fixed;
JNA 5.19.1's public invocation implementation retains a measured 120-byte Java
heap allocation per full event service pass.

## 6. Android capture and handoff

Production capture requests Android playback capture for `USAGE_MEDIA`,
`USAGE_GAME`, and `USAGE_UNKNOWN` at 48,000 Hz, stereo, PCM 16-bit. The
`AudioRecord` buffer is at least the platform minimum and at least four normal
chunks. Short aligned reads accumulate into the current pool slot. Only a
complete 3,840-byte chunk is published; a partial final chunk is returned to the
pool during stop and never advertised as 20 ms. Non-four-byte-aligned, negative,
or oversized results are capture failures.

The pool preallocates four slots, each with a 3,840-byte PCM array and a
3,875-byte Wire array. Ownership moves exactly:

```text
FREE -> CAPTURE -> READY -> SENDER -> FREE
```

If no free slot is available, capture reclaims/drops the oldest READY slot when
possible, preserving the newest audio. It never overwrites a SENDER-owned slot;
if all slots are capture/sender-owned, the new capture opportunity is counted as
a contention drop. Queues cannot grow.

Playback capture is not universal system-audio access. Android 10+ is required;
the source application must permit capture, use a capturable profile/usage, and
run in the same user profile. DRM, secure-content, work-profile, device, or app
policy may yield silence or deny capture.

## 7. Validation boundaries

Ordinary tests use fake/simulated streams to cover exact bytes, buffering,
asynchronous readiness, startup/runtime failure, repeated close, resource order,
and named-thread exit without requiring a device. `desktopExtendedTest` uses the
simulated production clock/parking cadence and is separately tagged.

`wasapiIntegrationTest` is opt-in and strict. On Windows it opens the current
default endpoint with fixed 48000/2/s16LE, exercises the event lifecycle, and
attempts an exact precomputed tone path. It does not skip incompatible formats,
fall back, retry, or enable automatic conversion. Passing fake/unit tests do not
prove listening quality, OS-wide leak freedom, or end-to-end latency.

## 8. Deferred work

Device picker, default-device hot switch, retry/fallback, exclusive mode,
resampling/format conversion, measured latency tuning, UDP Discovery, and
automatic reconnect remain unimplemented. A lock-free buffer is not planned
unless profiling demonstrates that the current short critical sections are a
problem.
