# AudioBridge System Sequence Diagram

> Version: v1.0  
> Status: Draft  
> Last Updated: 2026-07-22


# 1. Overview

This document defines the major interaction sequences inside AudioBridge.

The purpose is to describe:

- Device discovery
- Connection establishment
- Audio streaming
- Heartbeat
- Reconnection


---

# 2. Device Discovery Sequence


## Description

Before audio transmission, Android must discover available desktop receivers.


```mermaid
sequenceDiagram


participant A as Android

participant U as UDP Broadcast

participant D as Desktop


A->>U: Discovery Request

U->>D: Broadcast Message

D->>U: Discovery Response

U->>A: Device Information


```


---

# 3. Discovery Data Flow


```text

Android

|

| Broadcast

|

Desktop


Response:

- Device ID
- Device Name
- IP
- Port
- Version


```


---

# 4. TCP Connection Sequence


```mermaid
sequenceDiagram


participant A as Android

participant D as Desktop


A->>D: TCP Connect


D-->>A: Accept


A->>D: Handshake Request


D->>A: Handshake Response


A->>D: Session Ready


D->>A: Ready


```


---

# 5. Handshake Process


Handshake exchanges:


| Field | Description |
|-|-|
| Protocol Version | Compatibility |
| Device ID | Identification |
| Audio Format | PCM configuration |
| Capability | Feature support |


Example:


```
Version:

1.0


Sample Rate:

48000


Channel:

Stereo

```


---

# 6. Audio Streaming Sequence


```mermaid
sequenceDiagram


participant AR as AudioRecord

participant AS as Android Sender

participant N as Network

participant R as Receiver

participant B as Buffer

participant W as WASAPI


AR->>AS: PCM Frame


AS->>N: Audio Packet


N->>R: TCP Data


R->>B: PCM Write


B->>W: PCM Read


W->>W: Render Audio


```


---

# 7. Audio Frame Timing


Example:


```

Frame 1

Timestamp:

10:00:00.000


Duration:

20ms



Frame 2

Timestamp:

10:00:00.020


Duration:

20ms


```


---

# 8. Heartbeat Sequence


Purpose:

Detect broken connection.


```mermaid
sequenceDiagram


participant A as Android

participant D as Desktop


D->>A: Heartbeat


A->>D: Heartbeat Ack


Note over A,D:

Timeout:

15 seconds


```


---

# 9. Network Failure Sequence


```mermaid
sequenceDiagram


participant A as Android

participant D as Desktop


A->>D: Audio Packet


D--xA: Connection Lost


D->>D: Detect Timeout


D->>D: Enter Reconnecting


D->>A: Reconnect


A->>D: Handshake


A->>D: Resume Streaming


```


---

# 10. Buffer Starvation Sequence


When network delay occurs:


```mermaid
sequenceDiagram


participant N as Network

participant B as Buffer

participant P as Player


N->>B: Packet Delay


B->>P: Buffer Empty


P->>P: Insert Silence


N->>B: Resume Data


B->>P: Continue Playback


```


---

# 11. Application Startup Sequence


```mermaid
sequenceDiagram


participant UI as JavaFX

participant SM as SessionManager

participant NET as Network


UI->>SM: Start


SM->>NET: Initialize


NET->>SM: Ready


SM->>UI: Update Status


```


---

# 12. Shutdown Sequence


```mermaid
sequenceDiagram


participant UI as User

participant APP as Application

participant AUDIO as Renderer

participant NET as Network


UI->>APP: Exit


APP->>AUDIO: Stop


APP->>NET: Close Connection


NET->>APP: Closed


APP->>APP: Release Resource


```


---

# 13. Complete System Flow


```mermaid
flowchart LR


Discovery

-->

Handshake

-->

Capture

-->

Packetize

-->

Transport

-->

Decode

-->

Buffer

-->

Render


```


---

# 14. Design Rules


## Rule 1

UI never controls audio thread directly.


---

## Rule 2

Network never writes directly to audio device.


---

## Rule 3

Audio renderer only reads from buffer.


---

## Rule 4

State transition must be event driven.


---

# 15. Future Extension


Future sequences:


- Multi device synchronization
- UDP streaming
- Codec negotiation
- Secure handshake


---

# End


This document defines the runtime interaction model of AudioBridge.
