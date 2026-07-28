# AudioBridge Thread Model

> Simulated Renderer status: implemented
> Last updated: 2026-07-28

## 1. Desktop execution model

The current Desktop application is headless. Each accepted TCP channel owns a
Session and, after a legal handshake, one dedicated simulated Renderer platform
thread.

```mermaid
flowchart LR
    TCP["TCP socket"] --> EL["Netty EventLoop"]
    EL --> DEC["PacketDecoder"]
    DEC --> HANDLER["AudioChannelHandler"]
    HANDLER --> SESSION["AudioSession / AudioPipeline"]
    SESSION --> RING["Bounded PCM RingBuffer"]
    RING --> RENDER["One Renderer thread per Session"]
    RENDER --> OUTPUT["PcmOutput"]
    OUTPUT -. future .-> WASAPI["WASAPI backend"]
```

`PacketDecoder` is a Netty `ByteToMessageDecoder` and runs on the channel's
EventLoop. There is no separate Decoder thread. The Renderer is the consumer
side of the existing SPSC PCM handoff; it does not run on the EventLoop.

## 2. Netty EventLoop responsibilities

The EventLoop performs:

- TCP channel event handling and packet framing/validation.
- Session lookup and event dispatch.
- Handshake, heartbeat, control-policy, and audio-packet validation.
- A non-waiting attempt to copy PCM into the bounded RingBuffer.
- Renderer lifecycle signalling through `start()` and `stop()`.

It does not wait for PCM data, RingBuffer capacity, Renderer termination, or an
audio device. It never joins a Renderer thread and never calls a native audio
API. The producer uses `tryLock`; lock contention drops the complete incoming
PCM write and records the lost bytes.

## 3. Renderer thread and PCM handoff

Every managed Session owns exactly one `AudioPipeline` and one
`AudioRenderer`. The legal handshake path starts the Pipeline and its Renderer;
repeated start is idempotent. The default simulated implementation creates one
thread named `audiobridge-render-<sessionId>`.

```text
Netty EventLoop producer
        |
        | tryLock + aligned byte copy
        v
PcmRingBuffer (19200 bytes / 100 ms)
        |
        | tryLock + aligned byte copy
        v
Session Renderer thread (480 frames / 10 ms)
        |
        | complete 1920-byte period; missing suffix is zero-filled
        v
PcmOutput (currently DiscardingPcmOutput; future WASAPI backend)
```

The fixed format is 48000 Hz, stereo, signed 16-bit little-endian, so a sample
frame is four bytes. The stable defaults are:

- Render period: 480 frames, 1920 bytes, 10 ms.
- Startup/rebuffer threshold: 2880 frames, 11520 bytes, 60 ms.
- Per-Session RingBuffer capacity: 4800 frames, 19200 bytes, 100 ms.

The consumer never waits for PCM data or a RingBuffer lock. While prebuffering,
it leaves buffered PCM untouched and sends a complete silent period to the
output. In running state a short read zero-fills the unread suffix. Stable mode
then returns to prebuffering, limiting repeated partial reads while the buffer
recovers.

Normal RingBuffer and Renderer cycles allocate no temporary `byte[]`. The
Renderer owns one period-sized array for its lifetime. Metrics snapshots and
benchmark formatting are control/observation operations, not render-path
operations.

## 4. Timing model

`SimulatedAudioRenderer` schedules against absolute `System.nanoTime()`
deadlines. An on-time cycle advances the nominal deadline by exactly one
period. If wake-up lateness is at least one full period, the next deadline is
reanchored to `now + period`; missed periods are not replayed in a burst.

Injected non-negative jitter changes only the wait deadline. It never changes
the nominal cadence, PCM period size, or amount requested from the Pipeline.
Production waiting parks in bounded slices and rechecks stop/interrupt between
slices.

## 5. Lifecycle and shutdown

Renderer `stop()` is idempotent and asynchronous: it publishes the stop signal,
wakes the thread, and returns the shared termination future without joining.
Normal shutdown finishes in `STOPPED`; a wait/output failure finishes in
`FAILED` and is delivered to the Session on the owning EventLoop.

`SessionManager` gives each managed Session one shared shutdown completion.
Concurrent `closeAll()` calls reuse it, and Channel-inactive races select one
shutdown owner. Server-wide completion aggregates both the Channel close
future and Renderer termination, preserving failures from stop, Channel close,
and Renderer termination. `AudioServer.stop()` may wait for the aggregate only
at the application-shutdown boundary, never from an EventLoop.

Tests verify Renderer termination by bounded futures, `threadAlive == false`,
and an in-JVM lookup for the exact `audiobridge-render-*` test thread name.
This is JVM-level test evidence; a separate PowerShell process cannot enumerate
Java thread names.

## 6. Other current and future threads

- The default deterministic profile coordinates a real Renderer thread and a
  producer without relying on wall-clock sleeps.
- The separately tagged extended profile uses the production monotonic clock,
  parking strategy, and real cadence; it is excluded from normal `test` runs.
- JavaFX, Android capture, heartbeat scheduling, JNA, and WASAPI callback
  execution remain unimplemented.
- Future native render callbacks must remain bounded, non-blocking, and free of
  per-cycle allocation/logging/network access.
