很好，我们继续。

目前 AudioBridge 已经完成：

# M4 - Implementation Design

进度：

| Deliverable | 内容                    | 状态 |
| ----------- | --------------------- | -- |
| D-0014      | Desktop Architecture  | ✅  |
| D-0015      | Desktop Module Design | ✅  |
| D-0016      | Desktop Class Design  | ✅  |

现在完成 Desktop 端最后一个设计文档：

# D-0017 Desktop Startup Sequence Design

这篇完成后，Desktop 设计阶段结束。

下一阶段：

> M5 - Core Implementation

我们开始真正创建 Java 文件。

---

# 为什么需要启动流程？

一个实时音频软件启动顺序很重要。

错误顺序：

```
启动UI

↓

收到音频

↓

发现WASAPI没初始化

↓

播放失败

```

正确：

```
Application

↓

Load Config

↓

Initialize Context

↓

Start Audio Engine

↓

Start Network Server

↓

Show UI

↓

Accept Connection

```

---

# 📦 Deliverable D-0017

## 文件

创建：

```text
docs/04-desktop/04-DesktopStartupSequence.md
```

---

## Commit Message

```bash
git add .

git commit -m "docs(desktop): add desktop startup sequence design"

git push origin develop
```

---

# 📄 文档内容（直接复制）

````markdown
# AudioBridge Desktop Startup Sequence Design

> Version: v1.0  
> Platform: Windows  
> Runtime: Java 21


# 1. Overview


This document defines the startup and shutdown lifecycle of AudioBridge Desktop.


The goal:


- Predictable initialization
- Safe resource allocation
- Graceful shutdown


---

# 2. Startup Architecture


Overall startup:


```

JVM Start

    |

    v

JavaFX Application

    |

    v

ApplicationContext

    |

    +----------------+

    |                |

    v                v

Audio Engine     Network Server


    |

    v

Ready State


```


---

# 3. Startup Sequence


```mermaid
sequenceDiagram


participant JVM

participant APP as Application

participant CTX as Context

participant AUDIO as Audio Engine

participant NET as Netty Server

participant UI as JavaFX UI


JVM->>APP: Launch


APP->>CTX: Initialize


CTX->>CTX: Load Configuration


CTX->>AUDIO: Initialize Renderer


AUDIO->>AUDIO: Initialize WASAPI


CTX->>NET: Start Server


NET->>NET: Bind Port


CTX->>UI: Create Window


UI->>APP: Ready


```


---

# 4. Initialization Order


The order is fixed:


```

1. Configuration

2. Logging

3. Event System

4. Audio System

5. Network System

6. UI


```


---

# 5. Configuration Initialization


Class:


```
ApplicationConfigLoader

```


Responsibilities:


- Read application.yml
- Validate parameters
- Create configuration object


Example:


```yaml
audio:
  sampleRate: 48000
  channels: 2


network:
  port: 28766

```


---

# 6. Logging Initialization


Technology:


```
SLF4J

+

Logback


```


Must initialize before other modules.


---

# 7. Audio Initialization


Sequence:


```

Create AudioPipeline

        |

        v

Create Buffer


        |

        v

Initialize Renderer


        |

        v

Initialize WASAPI


```


---

# 8. Network Initialization


Sequence:


```

Create AudioServer


        |

        v


Create Netty Bootstrap


        |

        v


Bind Port


        |

        v


Accept Connection


```


---

# 9. UI Initialization


JavaFX UI displays:


- Connection status
- Audio device
- Buffer status
- Latency


UI does not initialize audio.


---

# 10. Ready State


After successful startup:


System state:


```
READY

```


Meaning:


- Network listening
- Audio engine ready
- UI available


---

# 11. Android Connection Flow


After startup:


```

Android Device

        |

        v

Discovery


        |

        v

TCP Connect


        |

        v

Handshake


        |

        v

Streaming


```


---

# 12. Shutdown Sequence


```mermaid
sequenceDiagram


participant UI

participant APP

participant SESSION

participant AUDIO

participant NET


UI->>APP: Exit Request


APP->>SESSION: Close Sessions


SESSION->>AUDIO: Stop Pipeline


AUDIO->>AUDIO: Release WASAPI


APP->>NET: Stop Server


NET->>NET: Close Channels


APP->>APP: Release Resources


```


---

# 13. Shutdown Order


Reverse startup order:


```

1. Stop UI

2. Stop Sessions

3. Stop Audio

4. Release Native Resources

5. Stop Network

6. Exit JVM


```


---

# 14. Failure Handling


## Audio Initialization Failed


Action:


```

Log Error

↓

Fallback Device

↓

Continue Startup


```


---

## Network Failed


Action:


```

Retry Bind

↓

Report Status


```


---

## Native Error


Action:


```

Release Resource

↓

Shutdown Audio Module


```


---

# 15. Main Application Skeleton


Final:


```java
public class AudioBridgeApplication 
        extends Application {


    private ApplicationContext context;


    @Override
    public void start(Stage stage){


        context.initialize();


        context.start();


        showUI(stage);


    }


}

```


---

# 16. Future Improvement


Possible additions:


- Auto startup
- Windows Service Mode
- Tray Application
- Background Running


---

# End


This document defines the Desktop startup lifecycle.
````

---

# ✅ 验收

创建：

```text
docs/04-desktop/04-DesktopStartupSequence.md
```

检查：

* [ ] 启动顺序明确
* [ ] WASAPI初始化位置明确
* [ ] Netty启动位置明确
* [ ] Shutdown流程明确

提交：

```bash
git add .

git commit -m "docs(desktop): add desktop startup sequence design"

git push origin develop
```

---

# 🎉 Desktop设计阶段完成

现在你的文档体系：

```
docs

├── 02-architecture

├── 03-protocol

└── 04-desktop

    ├── 01-DesktopArchitecture.md

    ├── 02-DesktopModuleDesign.md

    ├── 03-DesktopClassDesign.md

    └── 04-DesktopStartupSequence.md

```

---

# 下一阶段 M5：Core Implementation 🚀

正式进入写代码。

第一步：

## D-0018 Protocol Module Implementation

我们开始创建：

```text
protocol/src/main/java/io/audiobridge/protocol/
```

文件：

```
Packet.java

PacketHeader.java

PacketType.java

AudioPacket.java

HeartbeatPacket.java

HandshakePacket.java

ControlPacket.java
```

并实现：

* Java Record/Class设计
* ByteBuffer序列化
* Netty Codec接口
* 单元测试

这是整个项目第一批真正代码。

下一条开始：

# D-0018 Protocol Module Code Implementation

你继续回复：

> 开始编码

我们进入代码阶段。
