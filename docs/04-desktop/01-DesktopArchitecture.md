# AudioBridge Desktop Architecture

> Platform: Windows 10+
> Runtime: Java 21
> Native bridge: JNA/JNA Platform 5.19.1
> Last updated: 2026-07-29

## 1. Current boundary

The implemented Desktop application is a headless Netty TCP receiver with a
per-connection Session, bounded PCM buffering, and production WASAPI playback.
It is not yet a JavaFX desktop product and it has no device picker,
configuration persistence, or reconnection controller.

| Implemented | Deferred |
|---|---|
| Netty TCP server and packet codec | JavaFX UI |
| Session/handshake state machine | Android capture/sending |
| Fixed 48000/2/s16LE PCM contract | UDP Discovery |
| Bounded RingBuffer and metrics | Automatic reconnection |
| Shared event-driven `IAudioClient3` output | Device picker and hot switch |
| Default `eRender`/`eMultimedia` endpoint | Endpoint retry/fallback |
| Async readiness and fail-and-close cleanup | Exclusive mode and resampler |
| Simulated deterministic/extended tests | Final buffer/latency tuning |

The stable prebuffer is 60 ms. No current result establishes end-to-end
latency below 50 ms.

## 2. Implemented component flow

```mermaid
flowchart LR
    CLIENT["Android-compatible TCP client"] --> NETTY["Netty server / codec"]
    NETTY --> HANDLER["AudioChannelHandler"]
    HANDLER --> MANAGER["SessionManager"]
    MANAGER --> SESSION["AudioSession"]
    SESSION --> PIPELINE["AudioPipeline"]
    PIPELINE --> RING["PcmRingBuffer"]
    RING --> RENDERER["WasapiAudioRenderer"]
    RENDERER --> STREAM["JnaWasapiStream"]
    STREAM --> DEVICE["Default multimedia render endpoint"]
```

Dependency and execution rules:

- Network routing calls Session policy, not native audio APIs.
- `AudioPipeline` and `PcmRingBuffer` have no Netty or platform dependency.
- `WasapiAudioRenderer` isolates the renderer lifecycle from Session policy.
- `JnaWasapiStream` and small COM wrappers isolate Windows-specific calls.
- Device calls are confined to one dedicated renderer thread per accepted
  Session.
- `PcmOutput`/`DiscardingPcmOutput` are used only by the simulated renderer.

## 3. Application composition

The public `ApplicationContext()` and `ApplicationContext(int port)`
constructors inject:

```text
WasapiAudioRendererFactory
  + WasapiRendererConfig.stableDefault()
  + JnaWasapiStreamFactory
```

The package-private constructor accepts an `AudioRendererFactory` for ordinary
device-independent tests. A bare `SessionManager()` still creates the
simulated/discarding renderer as an explicit low-level default; it is not the
public production application composition.

`ApplicationContext.initialize()` builds objects only. Server start opens no
endpoint. A Session renderer is created on Channel activation, but the native
stream opens only when a valid first handshake calls `renderer.start()`.

## 4. Network and Session layers

`AudioServer` owns the listening Channel plus Netty boss/worker groups.
`NettyInitializer` installs `PacketDecoder`, `PacketEncoder`, and one
`AudioChannelHandler`. `SessionManager` owns `ChannelId -> AudioSession` and
aggregates Channel close with renderer termination.

A legal handshake is asynchronous. The handler returns to the EventLoop while
the WASAPI renderer thread opens/starts the device. Its readiness callback is
posted back to the Channel EventLoop before state transition and response
write. `ACCEPTED` means native `Start` has succeeded, not merely that the format
was accepted.

Startup failure writes `SERVER_ERROR` and closes after the write. Runtime
renderer failure marks the already accepted Session `FAILED`, removes it, and
closes its Channel through an EventLoop handoff.

## 5. Audio and native layers

The only accepted format is PCM 48000 Hz, stereo, signed 16-bit little-endian.
`AudioPipeline` publishes decoded audio to a fixed 19200-byte RingBuffer through
non-waiting operations. Stable WASAPI prebuffer is 2880 frames/60 ms.

The native renderer uses the default Windows `eRender`/`eMultimedia` endpoint,
shared mode, `IAudioClient3`, the endpoint default shared engine period, and
`AUDCLNT_STREAMFLAGS_EVENTCALLBACK`. It waits on render plus stop events,
derives writable frames from endpoint padding, and reuses one endpoint-sized
scratch array.

The renderer thread owns COM initialization, device/enumerator/audio-client
interfaces, render/stop event handles, render client, and MMCSS `Audio`
registration. Cleanup is reverse-order and owner-thread confined. Cross-thread
stop only signals the stop event.

## 6. Shutdown and errors

EventLoop code only signals asynchronous close/stop. `AudioServer.stop()` is
the synchronous application boundary: it closes the listener, awaits Session
close plus renderer termination, then shuts down worker and boss EventLoops.
Repeated Session/renderer/server shutdown calls are idempotent.

The implementation does not retry another endpoint, convert the format, or
fall back to simulated output. An incompatible default endpoint remains a
visible native startup failure.

## 7. Validation boundary

Ordinary tests inject controllable/simulated/fake renderers. Native integration
is opt-in and exercises the actual current default endpoint. Tests cover
resource release order and named renderer-thread termination; this is not an
OS-wide leak proof. Listening quality, glitch rate, and true Android-to-Windows
end-to-end latency remain unmeasured.
