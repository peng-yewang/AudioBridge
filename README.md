# AudioBridge

AudioBridge is an open-source LAN audio bridge intended to stream lossless PCM
audio from Android to Windows with low latency.

## Current scope

The repository currently contains:

- `common`: shared-module placeholder;
- `protocol`: Java/Netty packet models and streaming codec;
- `desktop-app`: a headless Netty TCP receiver with Session lifecycle, a
  bounded PCM RingBuffer, simulated render profiles, and production WASAPI
  playback.

The public Desktop application composition uses JNA/JNA Platform 5.19.1 to open
the Windows default `eRender`/`eMultimedia` endpoint through an event-driven,
shared-mode `IAudioClient3` stream. The only supported format is 48000 Hz,
stereo, signed 16-bit little-endian PCM. Starting the server does not open an
audio device: a dedicated `audiobridge-wasapi-*` renderer thread opens the
endpoint only after a legal handshake, and `ACCEPTED` is sent only after the
native client has started successfully.

Ordinary tests inject fake, controllable, or simulated renderers and do not
depend on an audio device. `PcmOutput` and `DiscardingPcmOutput` belong only to
the simulated renderer path; production playback does not route through them.

Android capture/sending, UDP Discovery, automatic reconnect, JavaFX, device
selection/hot switching, retry/fallback, exclusive mode, and resampling are not
implemented. The stable Desktop prebuffer is currently 60 ms, so the project
does not claim the target end-to-end latency below 50 ms. See
[`docs/00-project/01-CurrentStatus.md`](docs/00-project/01-CurrentStatus.md) for
the audited evidence and remaining risks.

## Requirements

- Windows 10 or later for production WASAPI output
- JDK 21
- The checked-in Gradle wrapper

## Build and test

```powershell
.\gradlew.bat clean build
.\gradlew.bat :protocol:test
.\gradlew.bat :desktop-app:test
```

The native integration task is opt-in, uses the current default multimedia
render endpoint, and fails if that endpoint rejects the fixed PCM format. It
does not skip to a fallback device or enable automatic conversion:

```powershell
.\gradlew.bat :desktop-app:wasapiIntegrationTest --rerun-tasks
```

The separately tagged simulated stability profile defaults to 30 minutes; for
a one-minute engineering check:

```powershell
.\gradlew.bat ':desktop-app:desktopExtendedTest' '-Daudiobridge.extendedDurationMinutes=1' '--rerun-tasks'
```

## Run the desktop receiver

```powershell
.\gradlew.bat :desktop-app:run
.\gradlew.bat :desktop-app:run --args="30123"
```

The headless receiver listens on TCP port `28766` by default; the optional
single argument selects another port. Stop it with `Ctrl+C`. The shutdown hook
closes accepted channels, waits at the application boundary for renderer
termination, and then shuts down Netty event-loop groups.
