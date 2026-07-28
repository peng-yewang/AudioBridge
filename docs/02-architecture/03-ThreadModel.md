# AudioBridge Thread Model

> Desktop Audio Core status: implemented
> Last updated: 2026-07-28

## 1. Desktop execution model

The current Desktop application is headless. It has Netty threads and a
bounded PCM handoff; JavaFX and the audio-render thread are future components.

```mermaid
flowchart LR
    TCP["TCP socket"] --> EL["Netty EventLoop"]
    EL --> DEC["PacketDecoder"]
    DEC --> HANDLER["AudioChannelHandler"]
    HANDLER --> SESSION["AudioSession / AudioPipeline"]
    SESSION --> RING["Bounded PCM RingBuffer"]
    RING -. future .-> RENDER["Audio render thread"]
    RENDER -. future .-> WASAPI["WASAPI"]
```

`PacketDecoder` is a Netty `ByteToMessageDecoder` and runs on the channel's
Netty EventLoop. There is no separate Decoder thread in the current
implementation.

## 2. Netty EventLoop responsibilities

The EventLoop performs:

- TCP channel event handling.
- Packet framing and validation.
- Session lookup and event dispatch.
- Handshake, heartbeat, control-policy, and audio-packet validation.
- A non-waiting attempt to copy PCM into the bounded ring buffer.

It must not perform blocking I/O, wait for PCM capacity, wait for a ring-buffer
lock, call a renderer, or access WASAPI. The producer uses `tryLock`; lock
contention drops the complete incoming PCM write and records the lost bytes.

## 3. PCM handoff

Cross-thread communication is chosen for the data being transferred. It is not
a project rule that every boundary uses a `BlockingQueue`.

The high-frequency PCM boundary uses one fixed-capacity SPSC byte ring:

```text
Netty EventLoop producer
        |
        | tryLock + aligned byte copy
        v
PcmRingBuffer
        |
        | tryLock + aligned byte copy
        v
Future audio-render consumer
```

The consumer never waits for data or lock ownership. An unavailable lock or an
empty/short buffer returns fewer bytes, and the future renderer supplies
silence for the remainder of its own output buffer.

## 4. Lifecycle operations

Normal `read` and `write` paths allocate no temporary byte arrays. `clear` and
pipeline `reset` are lifecycle operations, not render-callback operations;
they run after the pipeline is stopped. Session and pipeline shutdown are
idempotent.

`AudioPipeline.accept` uses a non-waiting shared lifecycle lock. `start`,
`stop`, and `reset` take the exclusive side only at lifecycle boundaries, so a
completed `stop/reset` cannot be followed by a write that entered earlier.
Current Session ownership keeps these calls serialized on the same EventLoop.

`SessionManager.closeAll` schedules each close transition on that Channel's
EventLoop and returns a `CompletableFuture` without waiting. `AudioServer.stop`
is the application-shutdown boundary: it waits for the aggregate result before
shutting down the worker group. It must not be invoked from a Netty EventLoop.

## 5. Future threads

JavaFX, an audio-render thread, heartbeat scheduling, Android capture, and
WASAPI callback execution are not implemented. When added:

- UI work stays on the JavaFX Application Thread.
- Renderer callbacks perform only bounded buffer reads and PCM copies.
- Renderer callbacks do not allocate, log, access the network, or wait.
- Native/platform code remains isolated from the network layer.
