# AudioBridge System Architecture

> Version: v1.0  
> Status: Draft  
> Last Updated: 2026-07-22

---

# 1. Overview

This document defines the overall software architecture of AudioBridge.

The objective is to establish a modular, maintainable, cross-platform architecture that separates business logic from platform-specific implementations.

This document serves as the architectural baseline for all future development.

---

# 2. Design Goals

The architecture must satisfy the following objectives:

- High cohesion
- Low coupling
- Platform independence
- Easy testing
- Easy maintenance
- Extensible plugin architecture
- Long-term scalability

---

# 3. Overall Architecture

```mermaid
flowchart LR

subgraph Android
UI[Compose UI]
Service[Foreground Service]
Capture[Audio Capture]
Sender[TCP Sender]
Discovery[Discovery Client]
end

subgraph Network
TCP[TCP Transport]
end

subgraph Desktop
Receiver[TCP Receiver]
Buffer[Ring Buffer]
Player[Audio Player]
DesktopUI[JavaFX UI]
end

UI --> Service
Service --> Capture
Capture --> Sender
Sender --> TCP

Discovery --> Sender

TCP --> Receiver
Receiver --> Buffer
Buffer --> Player

DesktopUI --> Receiver
DesktopUI --> Player
```

---

# 4. Module Architecture

AudioBridge is divided into five top-level modules.

| Module | Responsibility |
|---------|----------------|
| android-app | Android application |
| desktop-app | Desktop application |
| protocol | Shared communication protocol |
| common | Shared utilities |
| docs | Design documentation |

---

# 5. Android Architecture

Android application consists of the following layers.

```mermaid
flowchart TB

UI

↓

Service

↓

Capture

↓

Transport

↓

Protocol
```

### UI

Responsible for:

- Device list
- Connect
- Disconnect
- Settings

### Service

Responsible for:

- Foreground lifecycle
- Audio session management

### Capture

Responsible for:

- AudioPlaybackCapture API
- PCM generation

### Transport

Responsible for:

- TCP communication
- Packet transmission
- Heartbeat

---

# 6. Desktop Architecture

```mermaid
flowchart TB

JavaFX UI

↓

Controller

↓

Receiver

↓

Ring Buffer

↓

Audio Player

↓

WASAPI
```

### JavaFX

Display:

- Device status
- Playback status
- Statistics
- Configuration

### Receiver

Receive protocol packets.

### Ring Buffer

Absorb network jitter.

Provide stable PCM stream.

### Audio Player

Provide unified playback interface.

Current implementation:

WASAPI.

Future implementations:

- ASIO
- PipeWire
- CoreAudio

---

# 7. Protocol Module

The protocol module is shared by Android and Desktop.

Responsibilities:

- Packet definition
- Serialization
- Deserialization
- Heartbeat
- Discovery
- Control packet

The protocol module contains no platform-specific code.

---

# 8. Common Module

Common utilities include:

- Logger
- Configuration
- Utilities
- Exception hierarchy
- ByteBuffer helpers

---

# 9. Audio Pipeline

```mermaid
flowchart LR

AudioPlaybackCapture

-->

PCM

-->

Packet Encoder

-->

TCP

-->

Packet Decoder

-->

Ring Buffer

-->

Audio Player

-->

Speaker
```

---

# 10. Thread Model

Android

| Thread | Responsibility |
|---------|----------------|
| UI | Compose |
| Capture Thread | Audio capture |
| Sender Thread | Network |
| Heartbeat Thread | Keep alive |

Desktop

| Thread | Responsibility |
|---------|----------------|
| JavaFX | UI |
| Receiver Thread | TCP receive |
| Playback Thread | Audio playback |
| Heartbeat Thread | Keep alive |

Thread communication shall always use queues.

No thread may directly manipulate another thread's internal state.

---

# 11. Module Dependencies

```mermaid
flowchart LR

android-app --> protocol
android-app --> common

desktop-app --> protocol
desktop-app --> common

protocol --> common
```

Rules:

- android-app must not depend on desktop-app
- desktop-app must not depend on android-app
- protocol must not depend on platform modules

---

# 12. Package Convention

Desktop

```
desktop-app
└── src/main/java
    └── io.audiobridge.desktop
        ├── ui
        ├── controller
        ├── network
        ├── player
        ├── buffer
        ├── config
        └── statistics
```

Android

```
android-app
└── app/src/main/java
    └── io.audiobridge.android
        ├── ui
        ├── service
        ├── capture
        ├── network
        ├── protocol
        └── discovery
```

---

# 13. Architecture Principles

The following rules must always be respected.

1. Business logic must not depend on UI.

2. Platform code must be isolated.

3. Every module has a single responsibility.

4. All communication goes through interfaces.

5. Shared logic belongs to common.

6. Protocol module is platform-independent.

---

# 14. Architecture Decision Summary

| ADR | Decision |
|------|----------|
| ADR-001 | Java 21 |
| ADR-002 | JavaFX |
| ADR-003 | Kotlin + Compose |
| ADR-004 | Netty |
| ADR-005 | TCP |
| ADR-006 | JNA + WASAPI |
| ADR-007 | Ring Buffer |

Detailed ADR documents will be created later.

---

# 15. Future Extension

Future versions may extend the architecture with:

- Plugin system
- Linux backend
- macOS backend
- Opus codec
- FLAC transport
- Remote control
- Multi-device synchronization

---

# End

This architecture document defines the software architecture baseline for AudioBridge Version 1.0.

All implementation should follow the architecture described above.