# AudioBridge

AudioBridge is an open-source, low-latency LAN audio bridge intended to stream lossless PCM audio from Android to Windows.

## Current scope

The repository currently contains:

- `common`: shared-module placeholder
- `protocol`: Java/Netty packet models and streaming codec
- `desktop-app`: headless Netty TCP receiver skeleton

Android capture, JavaFX, buffering, JNA and WASAPI playback are not implemented yet. See [`docs/00-project/01-CurrentStatus.md`](docs/00-project/01-CurrentStatus.md) for the audited status.

## Requirements

- JDK 21
- The checked-in Gradle wrapper

## Build and test

```powershell
.\gradlew.bat projects
.\gradlew.bat clean build
.\gradlew.bat :protocol:test
.\gradlew.bat :desktop-app:test
```

## Run the desktop receiver

```powershell
.\gradlew.bat :desktop-app:run
.\gradlew.bat :desktop-app:run --args="30123"
```

The current headless receiver listens on TCP port `28766` by default; the optional single argument selects another port. Stop it with `Ctrl+C`; the shutdown hook closes accepted channels and Netty event-loop threads.
