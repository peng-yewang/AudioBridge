# AudioBridge Desktop Startup Sequence

> Platform: Windows 10+
> Runtime: Java 21
> Current entry point: headless
> Last updated: 2026-07-29

## 1. Process startup

The implemented process startup does not initialize JavaFX or open an audio
device:

```mermaid
sequenceDiagram
    participant JVM
    participant APP as AudioBridgeApplication
    participant CTX as ApplicationContext
    participant NET as AudioServer
    participant SM as SessionManager

    JVM->>APP: main([optional port])
    APP->>CTX: construct production WASAPI composition
    APP->>CTX: initialize()
    CTX->>SM: create with WasapiAudioRendererFactory
    CTX->>NET: create server
    APP->>JVM: register shutdown hook
    APP->>CTX: start()
    CTX->>NET: bind TCP port
    NET-->>APP: listening
```

`ApplicationContext` construction and `initialize()` create Java objects only.
No COM apartment, endpoint, Windows event, MMCSS registration, or renderer
thread exists at this point. The default TCP port is 28766; the CLI accepts one
explicit port from 1 through 65535.

## 2. Connection and native readiness

Channel activation creates an `AudioSession`, fixed-capacity `AudioPipeline`,
and one `WasapiAudioRenderer` object. It still does not open the endpoint. The
native lifecycle starts only after a legal first handshake with the exact fixed
format.

```mermaid
sequenceDiagram
    participant C as Client
    participant EL as Netty EventLoop
    participant S as AudioSession
    participant R as WASAPI renderer thread
    participant W as JNA/WASAPI

    C->>EL: HANDSHAKE 48000/2/16
    EL->>S: onHandshake
    S->>S: start Pipeline; enter NEGOTIATING
    S->>R: start; receive readiness Future
    EL-->>EL: return without blocking
    R->>W: CoInitializeEx + events
    R->>W: default eRender/eMultimedia endpoint
    R->>W: activate IAudioClient3
    R->>W: default shared engine period
    R->>W: initialize shared event stream
    R->>W: render client + prime + MMCSS + Start
    R-->>EL: readiness completion posted via ctx.executor()
    EL->>S: completeHandshake
    EL-->>C: HANDSHAKE_RESPONSE ACCEPTED
```

Native `IAudioClient.Start` is the readiness linearization point. `ACCEPTED` is
not written before it succeeds. Audio received while `NEGOTIATING` is a
protocol error.

## 3. Native acquisition order

On `audiobridge-wasapi-<sessionId>` the fixed order is:

1. `CoInitializeEx(COINIT_MULTITHREADED)`;
2. create auto-reset render event and manual-reset stop event;
3. create `IMMDeviceEnumerator`;
4. select default `eRender`/`eMultimedia` `IMMDevice`;
5. activate `IAudioClient3`;
6. construct PCM 48000/2/s16LE `WAVEFORMATEX`;
7. query `GetSharedModeEnginePeriod` and choose the default period;
8. call `InitializeSharedAudioStream(EVENTCALLBACK, defaultPeriod, format)` and
   `SetEventHandle`;
9. query endpoint buffer size, acquire `IAudioRenderClient`, and allocate the
   first endpoint-sized array for `JnaWasapiStream` (currently retained and
   length-validated, but not used by the hot render path);
10. construct the stream, prime the buffer with silence, and register MMCSS task
    `Audio`;
11. after `open()` returns, `WasapiAudioRenderer` allocates a second
    endpoint-sized fill array, used to prepare PCM for `stream.write`;
12. call `IAudioClient.Start`, then complete readiness.

Both arrays are fixed for this stream/renderer lifetime; normal render events
reuse the renderer fill array and do not allocate PCM arrays per event.

There is no picker, alternate endpoint, retry, exclusive mode, resampler, or
automatic format conversion.

## 4. Startup failures

- Unsupported handshake format never opens native resources. It produces
  `UNSUPPORTED_AUDIO_FORMAT` and closes after the response.
- Pipeline/factory synchronous failure produces `SERVER_ERROR` and closes.
- Native open/prime/start failure completes readiness exceptionally. The
  EventLoop moves the Session to `FAILED`, writes `SERVER_ERROR`, and closes
  after that write.
- A renderer stopped before readiness completes as startup cancellation; it
  cannot produce a late `ACCEPTED`.
- Bind failure rolls back the listener/EventLoop resources and the application
  invokes shutdown cleanup.

The application does not silently continue with simulated playback or another
device after native failure.

## 5. Render and runtime failure

After acceptance, the renderer waits on the native render/stop events. Each
render event queries padding and writes the available frames from the bounded
Pipeline, using stable 2880-frame/60 ms prebuffering and zero-fill on missing
PCM.

A native failure after readiness invokes the renderer failure listener.
`SessionManager` posts handling to the Channel EventLoop, marks the Session
`FAILED`, stops components, removes the Session, and closes the Channel. It does
not send a second handshake response.

## 6. Shutdown sequence

```mermaid
sequenceDiagram
    participant JVM as Shutdown hook/caller
    participant NET as AudioServer
    participant EL as Channel EventLoop
    participant R as Renderer thread
    participant W as WASAPI resources

    JVM->>NET: stop()
    NET->>NET: close listening Channel
    NET->>EL: SessionManager.closeAll()
    EL->>R: stop() / signal stop event
    EL-->>EL: return without join
    R->>W: IAudioClient.Stop
    R->>W: reverse-close MMCSS, COM interfaces, events, COM apartment
    R-->>NET: termination completion
    NET->>NET: await aggregate at application boundary
    NET->>NET: shutdown worker, then boss EventLoop group
```

Shutdown calls are idempotent. All native close operations remain on the
renderer owner thread; only stop-event signalling crosses threads. Tests use
bounded termination and named-thread checks. Those tests support the owned
resource cleanup contract but do not establish OS-wide leak freedom.

## 7. Deferred application startup

JavaFX, configuration files, UI readiness, UDP Discovery, Android connection
orchestration, automatic reconnect, device selection/hot switch, and retry are
not part of the current startup sequence. The next functional path is Android
capture/transport, followed by measured buffer and latency tuning.
