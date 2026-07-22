很好，我们继续。

目前 AudioBridge 已经进入：

# M4 - Implementation Design（实现设计阶段）

当前完成：

| Deliverable | 内容                          | 状态 |
| ----------- | --------------------------- | -- |
| D-0014      | Desktop Architecture Design | ✅  |

现在开始细化 Desktop 模块。

这一篇非常重要，因为它会决定后续 Java 代码目录结构。

我们之前确定：

技术栈：

```text
Java 21
+
JavaFX
+
Netty
+
JNA
+
WASAPI
```

现在要把它拆成真正的软件模块。

---

# 📦 Deliverable D-0015

# Desktop Module Design

---

## 创建文件

路径：

```text
docs/04-desktop/02-DesktopModuleDesign.md
```

---

## Commit Message

```bash
git add .

git commit -m "docs(desktop): add desktop module design"

git push origin develop
```

---

# 📄 文档内容

直接复制：

````markdown
# AudioBridge Desktop Module Design

> Version: v1.0  
> Platform: Windows  
> Runtime: Java 21


# 1. Overview


This document defines the internal module structure of AudioBridge Desktop application.


Desktop responsibilities:


- Accept audio connection
- Receive PCM stream
- Buffer audio
- Render audio
- Manage devices
- Provide UI


---

# 2. Module Architecture


```
desktop-app


├── application

├── ui

├── network

├── protocol

├── session

├── audio

├── native

├── config

└── common


```


---

# 3. Application Module


Package:


```
io.audiobridge.desktop.application

```


Responsibility:


Application lifecycle.


Classes:


```
AudioBridgeApplication

ApplicationContext

ShutdownManager

```


---

# 4. UI Module


Package:


```
io.audiobridge.desktop.ui

```


Technology:


JavaFX


Responsibilities:


- Display status
- User operations
- Settings


Structure:


```
ui


├── controller

├── view

├── model

└── service


```


---

# 5. Network Module


Package:


```
io.audiobridge.desktop.network

```


Based on:


```
Netty

```


Responsibilities:


- TCP Server
- Connection accept
- Packet transmission


Classes:


```
AudioServer


ChannelInitializer


NetworkHandler


```


Architecture:


```

TCP Connection


↓

Netty Pipeline


↓

Packet Decoder


↓

Session Manager


```


---

# 6. Protocol Module


Package:


```
io.audiobridge.protocol

```


Shared module.


Responsibilities:


- Packet definition
- Encoder
- Decoder


Classes:


```
Packet

PacketHeader

AudioPacket

HeartbeatPacket

ControlPacket


```


---

# 7. Session Module


Package:


```
io.audiobridge.desktop.session

```


Responsibility:


Manage connection lifecycle.


Main class:


```java
SessionManager

```


Responsibilities:


- Create session
- Maintain state
- Handle disconnect
- Notify UI


---

# 8. Session Structure


```

Session


|

├── SessionId

├── Channel

├── State

├── AudioContext


```


---

# 9. Audio Module


Package:


```
io.audiobridge.desktop.audio

```


Core module.


Responsibilities:


- PCM buffering
- Audio scheduling
- Rendering


Structure:


```

audio


├── buffer

├── renderer

├── device

└── pipeline


```


---

# 10. Audio Buffer


Package:


```
audio.buffer

```


Classes:


```
RingBuffer

JitterBuffer

BufferManager


```


Responsibilities:


```
Network Thread

        |

        v


Buffer


        |

        v


Audio Thread

```


---

# 11. Audio Renderer


Package:


```
audio.renderer

```


Interface:


```java
public interface AudioRenderer {


    void start();


    void write(byte[] data);


    void stop();


}

```


Implementation:


```
WasapiRenderer

```


---

# 12. Native Module


Package:


```
io.audiobridge.desktop.native

```


Technology:


```
JNA

```


Responsibilities:


- WASAPI binding
- Windows API call


Structure:


```

native


├── wasapi

├── win32

└── binding


```


---

# 13. WASAPI Module


Classes:


```
WasapiClient

WasapiDevice

WasapiBuffer


```


Architecture:


```

Java


↓

JNA


↓

COM Interface


↓

WASAPI


```


---

# 14. Configuration Module


Package:


```
config

```


Responsibilities:


- Load settings
- Save preferences


Classes:


```
ApplicationConfig

AudioConfig

NetworkConfig


```


---

# 15. Common Module


Package:


```
common

```


Contains:


- Utils
- Constants
- Exceptions


Example:


```
AudioConstants

NetworkConstants

```


---

# 16. Dependency Direction


Rules:


```

ui


 ↓


application


 ↓


session


 ↓


network


 ↓


protocol



audio


 ↓


native


```


Important:


Network must not directly call WASAPI.


---

# 17. Runtime Flow


```

Netty

↓

SessionManager

↓

AudioPipeline

↓

RingBuffer

↓

Renderer

↓

WASAPI


```


---

# 18. Thread Ownership


|Module|Thread|
|-|-|
|UI|JavaFX Thread|
|Network|Netty Thread|
|Session|Event Thread|
|Audio|Render Thread|
|Native|Audio Thread|


---

# 19. Exception Handling


Each module owns exceptions.


Example:


```
NetworkException

AudioException

NativeException

```


Upper layer decides recovery.


---

# 20. Testing Strategy


Unit Test:


- Packet handling
- Buffer
- State machine


Integration Test:


- TCP connection
- Audio playback


Native Test:


- WASAPI initialization


---

# End


This document defines the Desktop module design.
````

---

# ✅ 验收

创建：

```text
docs/04-desktop/02-DesktopModuleDesign.md
```

检查：

* [ ] 模块边界明确
* [ ] 依赖方向明确
* [ ] Java包结构确定
* [ ] WASAPI位置确定

提交：

```bash
git add .

git commit -m "docs(desktop): add desktop module design"

git push origin develop
```

---

# 下一阶段 D-0016

下一篇开始进入**代码级设计**：

文件：

```text
docs/04-desktop/03-DesktopClassDesign.md
```

会定义：

## 核心 Java 类

例如：

```java
AudioBridgeApplication

ApplicationContext


AudioServer

SessionManager

AudioSession


AudioPipeline

RingBuffer

JitterBuffer


AudioRenderer

WasapiRenderer


WasapiClient

```

并确定：

* 类职责
* 方法签名
* 依赖关系
* 生命周期

完成 D-0016 后，我们就可以开始真正创建：

```text
desktop-app/src/main/java
```

里的第一批代码。

继续推进。
