很好，我们继续。

目前项目已经进入核心架构阶段。

当前完成状态：

| Deliverable | 文档                                  | 状态 |
| ----------- | ----------------------------------- | -- |
| D-0001      | Project Vision                      | ✅  |
| D-0002      | Software Requirements Specification | ✅  |
| D-0003      | System Architecture                 | ✅  |
| D-0004      | Gradle Multi Module Skeleton        | ✅  |
| D-0005      | Thread Model                        | ✅  |
| D-0006      | Network Architecture                | ✅  |

今天进入：

> **Audio Pipeline（音频数据链路设计）**

这篇是 AudioBridge 的灵魂。

因为网络传输只是手段，真正决定体验的是：

```
Android 音频采集
        ↓
PCM 数据处理
        ↓
网络封包
        ↓
TCP传输
        ↓
抖动缓冲
        ↓
音频渲染
        ↓
WASAPI
        ↓
扬声器/DAC
```

如果这里设计不好：

即使 TCP 不丢包，也会：

* 卡顿
* 爆音
* 延迟越来越大
* 播放速度异常

---

# 📦 Deliverable D-0007

## Milestone

```text
M2 - Architecture Design
```

## 文件

```text
docs/02-architecture/05-AudioPipeline.md
```

## Commit Message

```bash
docs(architecture): add audio pipeline design
```

---

# 📄 文档内容（可直接复制）

````markdown
# AudioBridge Audio Pipeline Design

> Version: v1.0  
> Status: Draft  
> Last Updated: 2026-07-22


# 1. Overview

This document defines the audio processing pipeline of AudioBridge.

The audio pipeline is responsible for:

- Capturing audio
- Processing PCM data
- Packetizing audio frames
- Network transmission
- Buffer management
- Audio rendering


The main goal:

Provide stable, low latency and high quality audio playback.


---

# 2. Audio Pipeline Overview


```mermaid
flowchart LR


A[Android System Audio]


-->

B[AudioPlaybackCapture]


-->

C[PCM Frame]


-->

D[Audio Packet]


-->

E[TCP Transport]


-->

F[Packet Decoder]


-->

G[Jitter Buffer]


-->

H[Ring Buffer]


-->

I[Audio Renderer]


-->

J[WASAPI]


-->

K[Speaker/DAC]

```

---

# 3. Audio Format


Version 1.0 uses:


| Parameter | Value |
|-|-|
| Encoding | PCM |
| Bit Depth | 16 bit |
| Channels | Stereo |
| Sample Format | Signed Integer |
| Byte Order | Little Endian |


---

# 4. Sample Rate


Supported sample rates:


| Mode | Rate |
|-|-|
| Standard | 44100 Hz |
| HiFi | 48000 Hz |
| Future | 96000 Hz |


Default:


```
48000 Hz
```


Reason:

- Android compatibility
- WASAPI compatibility
- Music playback standard


---

# 5. Audio Frame


Audio data is processed by frame.


Example:


```
Sample Rate:

48000 Hz


Frame Duration:

20 ms


Samples:

48000 * 0.02

=

960 samples


Stereo:

960 * 2


PCM bytes:

960 * 2 * 2

=

3840 bytes

```


Therefore:


One audio frame:

```
3840 bytes
```


---

# 6. Android Capture Pipeline


```mermaid
flowchart TB


SystemAudio

-->

AudioPlaybackCapture

-->

AudioRecord

-->

PCM Buffer

-->

Frame Split

-->

Encoder

-->

Network


```


---

# 7. Android Capture Requirements


Capture component must:


- Run inside Foreground Service
- Avoid UI dependency
- Maintain stable sampling
- Handle interruption


---

# 8. PCM Processing


Input:


```
AudioRecord Buffer

```


Processing:


```
Raw PCM

↓

Frame Split

↓

Timestamp

↓

Packet Header

↓

Network


```


---

# 9. Packet Timing


Every audio frame contains:


```
Sequence Number

Timestamp

Duration

PCM Data

```


Example:


```
Frame 100

Timestamp:

10:00:01.123456


Duration:

20ms

```


---

# 10. Desktop Receiving Pipeline


```mermaid
flowchart LR


TCP

-->

Decoder

-->

Packet Queue

-->

Jitter Buffer

-->

Ring Buffer

-->

Renderer


```


---

# 11. Jitter Buffer


## Purpose


Network delay is not constant.


Example:


```
Packet Arrival


10ms

30ms

5ms

50ms


```


Jitter Buffer converts unstable arrival into stable output.


---

# 12. Jitter Buffer Strategy


Initial buffer:


```
50ms

```


Dynamic adjustment:


```
Low latency mode:

20ms


Stable mode:

100ms

```


---

# 13. Ring Buffer


The Ring Buffer connects network and audio rendering.


Structure:


```
+-----------------------+

|                       |

|   PCM Data            |

|                       |

+-----------------------+

        ↑

     Write


        ↓

      Read


```


---

# 14. Buffer State


Buffer states:


| State | Meaning |
|-|-|
| Empty | Audio starvation |
| Normal | Stable |
| Full | Network too fast |


---

# 15. Buffer Underflow


Problem:


```
Ring Buffer Empty

↓

No PCM Data

↓

Audio Crackle

```


Solution:


Insert silence.


```
Empty Buffer

↓

Generate Zero PCM

↓

Continue Playback

```


---

# 16. Buffer Overflow


Problem:


```
Network faster than playback

↓

Memory growth

↓

Latency increase

```


Solution:


Drop oldest frames.


---

# 17. Desktop Audio Renderer


Interface:


```java
public interface AudioRenderer {


    void start();


    void write(byte[] pcm);


    void stop();


}

```


Implementation:


Version 1:


```
WasapiRenderer

```


Future:


```
AsioRenderer

PipeWireRenderer

CoreAudioRenderer

```


---

# 18. WASAPI Design


Desktop uses:


```
JNA

+

WASAPI

```


Architecture:


```
Java

↓

JNA

↓

Native Windows API

↓

Audio Device


```


---

# 19. Latency Calculation


Total latency:


```
Capture Buffer

+

Network Delay

+

Jitter Buffer

+

Render Buffer

```


Target:


```
<50ms

```


Example:


```
Capture:

10ms


Network:

10ms


Jitter:

20ms


Render:

10ms


Total:

50ms

```


---

# 20. Performance Rules


Audio thread:


Allowed:

- Buffer read
- PCM copy


Forbidden:

- Logging
- Allocation
- Network operation
- UI update


---

# 21. Future Optimization


Possible improvements:


- Opus codec
- FLAC transport
- Adaptive bitrate
- UDP transport
- Hardware timestamp


---

# End


This document defines the AudioBridge audio pipeline.

All audio related implementations must follow this design.
````

---

# ✅ 验收清单

创建：

```text
docs/02-architecture/05-AudioPipeline.md
```

检查：

* [ ] 音频链路明确
* [ ] PCM 参数明确
* [ ] Buffer 策略明确
* [ ] WASAPI 位置明确
* [ ] 延迟模型明确

提交：

```bash
git add .

git commit -m "docs(architecture): add audio pipeline design"

git push origin develop
```

---

# 下一阶段 D-0008

下一篇：

```text
docs/02-architecture/06-StateMachine.md
```

设计：

## 系统状态机

包括：

Android：

```
Idle
 ↓
Discovering
 ↓
Connecting
 ↓
Streaming
 ↓
Paused
 ↓
Error
```

Desktop：

```
Offline
 ↓
Listening
 ↓
Connected
 ↓
Playing
 ↓
Recovering
```

以及：

* Session 状态
* Connection 状态
* Audio 状态
* Error 状态

这一篇完成后，我们会开始设计 **Protocol RFC**，也就是：

真正定义：

```java
AudioPacket

HeartbeatPacket

ControlPacket

DiscoveryPacket
```

的数据结构。

到这里，AudioBridge 的骨架基本就完整了。

继续推进。
