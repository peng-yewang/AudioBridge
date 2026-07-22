很好，我们继续。

目前 AudioBridge 已经完成了**系统级架构设计闭环**：

| Deliverable | 内容             | 状态 |
| ----------- | -------------- | -- |
| D-0001      | Project Vision | ✅  |
| D-0002      | SRS需求规格        | ✅  |
| D-0003      | 系统架构           | ✅  |
| D-0004      | Gradle工程骨架     | ✅  |
| D-0005      | 线程模型           | ✅  |
| D-0006      | 网络架构           | ✅  |
| D-0007      | 音频Pipeline     | ✅  |
| D-0008      | 状态机设计          | ✅  |

今天完成最后一篇架构阶段文档：

# **D-0009：系统时序设计**

这篇的作用：

把之前的：

* 模块
* 线程
* 网络
* 音频
* 状态

串起来。

完成后，我们进入真正的工程设计阶段：

> Protocol RFC + Java接口设计

---

# 📦 Deliverable D-0009

## Milestone

```text
M2 - Architecture Design
```

## 文件

```text
docs/02-architecture/07-SequenceDiagram.md
```

## Commit Message

```bash
docs(architecture): add system sequence diagrams
```

---

# 📄 文档内容（可直接复制）

````markdown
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
````

---

# ✅ 验收清单

创建：

```text
docs/02-architecture/07-SequenceDiagram.md
```

检查：

* [ ] Mermaid 图正常
* [ ] Discovery流程明确
* [ ] Handshake明确
* [ ] Streaming流程明确
* [ ] Reconnect流程明确

提交：

```bash
git add .

git commit -m "docs(architecture): add system sequence diagrams"

git push origin develop
```

---

# 🎉 架构阶段完成

至此：

## M2 Architecture Design

完成：

```
docs/
├── 02-architecture/
│
├── 01-SystemArchitecture.md
├── 02-ModuleDesign.md
├── 03-ThreadModel.md
├── 04-NetworkArchitecture.md
├── 05-AudioPipeline.md
├── 06-StateMachine.md
└── 07-SequenceDiagram.md
```

---

# 下一阶段：M3 Protocol Design（非常关键）

下一篇进入：

```
docs/03-protocol/
```

第一篇：

```
01-ProtocolSpecification.md
```

我们开始正式设计：

## AudioBridge Protocol v1.0

包括：

### Packet Header

```java
Magic
Version
Type
Sequence
Timestamp
PayloadLength
```

### Packet Types

```
DISCOVERY
HANDSHAKE
AUDIO
HEARTBEAT
CONTROL
DISCONNECT
```

### Java数据模型

最终会对应：

```
protocol/src/main/java/io/audiobridge/protocol/

├── Packet.java
├── PacketHeader.java
├── PacketType.java
├── AudioPacket.java
├── HeartbeatPacket.java
├── HandshakePacket.java
└── ControlPacket.java
```

---

从下一步开始，我们就从"架构设计"进入"代码接口设计"。

这也是 AudioBridge 从设计走向真正可运行软件的分界线。

继续推进。
