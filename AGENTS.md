# AudioBridge Agent Instructions

## Project Goal

AudioBridge streams Android system playback audio to desktop receivers over a LAN with low latency, stable playback and lossless PCM transport.

## MVP Target

The following items are target capabilities and are not all implemented yet.
See `docs/00-project/01-CurrentStatus.md` for the audited implementation status.

- Android 10+
- Windows receiver
- PCM 48 kHz / stereo / signed 16-bit little-endian
- TCP session transport
- UDP device discovery
- Netty desktop server
- WASAPI output
- Automatic reconnection
- Target end-to-end latency below 50 ms

## Technology Stack

- Java 21
- Kotlin
- Gradle
- JavaFX
- Netty
- JNA
- WASAPI
- JUnit 5

## Repository Rules

- Work on `develop` or `feature/*`.
- Never push directly to `main`.
- Keep protocol and implementation synchronized.
- Run tests before declaring a task complete.
- Do not silently change wire protocol fields.
- Protocol changes require documentation and tests.
- Avoid blocking or allocation in audio-render callbacks.
- Network code must not call native audio APIs directly.
- Keep platform-specific code isolated.

## Required Validation

Run on Windows PowerShell:

```powershell
.\gradlew.bat clean build
.\gradlew.bat :protocol:test
.\gradlew.bat :desktop-app:test
```
