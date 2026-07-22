很好，我们进入真正的开发阶段。

到目前为止，我们完成的是：

# M1-M3 设计阶段 ✅

```
产品定义
    ↓
需求分析
    ↓
系统架构
    ↓
协议设计
```

现在进入：

# M4 - Implementation Design（实现设计阶段）

这一阶段开始指导真正代码落地。

---

# 当前目标

先实现：

## Desktop Receiver（Windows端）

原因：

AudioBridge 的核心难点在 PC：

* Netty 接收
* PCM 缓冲
* WASAPI播放
* JavaFX管理
* 状态控制

Android 端相对简单：

```text
AudioRecord
    |
PCM
    |
Netty Client
    |
发送
```

所以先把 Windows 播放链路打通。

---

# M4 开发路线

整体计划：

```
M4.1 Desktop Architecture
        ↓
M4.2 Desktop Module Design
        ↓
M4.3 Netty Server Implementation
        ↓
M4.4 Protocol Module Implementation
        ↓
M4.5 Audio Buffer Implementation
        ↓
M4.6 WASAPI Integration
        ↓
M4.7 JavaFX UI
```

---

今天开始：

# 📦 Deliverable D-0014

# Desktop Architecture Design

---

## 创建文件

路径：

```
docs/04-desktop/01-DesktopArchitecture.md
```

---

## Commit

```bash
git add .

git commit -m "docs(desktop): add desktop architecture design"

git push origin develop
```

---

# 📄 文档内容

直接复制：

````markdown
# AudioBridge Desktop Architecture Design

> Version: v1.0  
> Platform: Windows  
> Runtime: Java 21


# 1. Overview


Desktop application is responsible for:


- Accepting Android connection
- Receiving audio packets
- Managing audio buffer
- Rendering PCM audio
- Providing user interface


Architecture:


```

Android

    |

    |

 TCP

    |

    v


Desktop Receiver


```


---

# 2. Technology Stack


|Component|Technology|
|-|-|
|Language|Java 21|
|UI|JavaFX|
|Network|Netty|
|Audio API|WASAPI|
|Native Bridge|JNA|
|Build|Gradle|
|Logging|SLF4J + Logback|


---

# 3. Desktop Module Architecture


```
desktop-app


├── application

├── ui

├── network

├── session

├── audio

├── native

├── config

└── common


```


---

# 4. Package Structure


```
io.audiobridge.desktop


├── application

│
├── ui

│
├── network

│
├── session

│
├── audio

│
├── native

│
└── config


```


---

# 5. Application Layer


Responsibility:


- Application startup
- Dependency initialization
- Lifecycle management


Main class:


```java
public class AudioBridgeApplication
        extends Application {


}

```


---

# 6. UI Layer


Technology:


JavaFX


Responsibilities:


- Connection status
- Audio device selection
- Volume control
- Settings


Components:


```
MainWindow

Controller

ViewModel

```


---

# 7. Network Layer


Based on Netty.


Responsibilities:


- TCP Server
- Packet decode
- Session management


Architecture:


```

Netty Server

      |

Channel Pipeline

      |

Packet Decoder

      |

Session Manager


```


---

# 8. Session Layer


Responsible for:


- Connection lifecycle
- Authentication
- State management


Main class:


```java
SessionManager

```


---

# 9. Audio Layer


Responsibilities:


- PCM buffering
- Audio rendering
- Device management


Components:


```

AudioBuffer


AudioRenderer


AudioDeviceManager


```


---

# 10. Native Layer


Technology:


JNA


Bridge:


```

Java

 |

JNA

 |

Windows API

 |

WASAPI


```


---

# 11. Audio Rendering Architecture


```

Audio Packet

        |

        v


Ring Buffer

        |

        v


Audio Renderer

        |

        v


WASAPI

        |

        v


Speaker


```


---

# 12. Thread Model


Threads:


```
JavaFX Thread


Netty EventLoop


Audio Render Thread


Heartbeat Thread


```


---

# 13. Startup Flow


```

Application Start


↓

Load Configuration


↓

Initialize Network


↓

Initialize Audio


↓

Start JavaFX


↓

Ready


```


---

# 14. Shutdown Flow


```

Close UI


↓

Stop Streaming


↓

Release WASAPI


↓

Close Netty


↓

Exit


```


---

# 15. Error Handling


Network error:


```
Reconnect

```


Audio error:


```
Restart Renderer

```


Native error:


```
Fallback Device

```


---

# 16. Configuration


File:


```
application.yml

```


Example:


```yaml
server:
  port: 28766


audio:
  sampleRate: 48000
  channels: 2


buffer:
  size: 100


```


---

# 17. Future Extension


Support:


- macOS CoreAudio
- Linux PipeWire
- Opus codec
- Multiple devices


---

# End


This document defines the Desktop application architecture.
````

---

# 完成后你的目录应该增加：

```
docs

├── 02-architecture

├── 03-protocol

└── 04-desktop

    └── 01-DesktopArchitecture.md

```

---

# 下一步 D-0015

下一篇：

```
docs/04-desktop/02-DesktopModuleDesign.md
```

会详细设计：

## desktop-app 模块内部

包括：

```text
application
    |
    |
session
    |
    |
network
    |
    |
audio
    |
    |
native
```

并开始确定：

Java 类：

```java
AudioBridgeApplication

SessionManager

AudioServer

AudioPipeline

RingBuffer

WasapiRenderer

DeviceManager
```

完成后，我们就可以开始创建第一个 Java 类。

---

你完成 D-0014 后告诉我：

> 完成，继续 D-0015

我们继续。
