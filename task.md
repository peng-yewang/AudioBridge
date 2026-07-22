很好，我们继续。

目前 AudioBridge 进入：

# M4 - Implementation Design

当前完成：

| Deliverable | 内容                          | 状态 |
| ----------- | --------------------------- | -- |
| D-0014      | Desktop Architecture Design | ✅  |
| D-0015      | Desktop Module Design       | ✅  |

现在进入：

# D-0016 Desktop Class Design

这一篇非常关键。

前面定义的是：

> 模块怎么划分

这一篇开始定义：

> 每个 Java 类具体负责什么

完成后，我们就可以开始真正创建：

```text
desktop-app/src/main/java/io/audiobridge/desktop
```

里的代码。

---

# 📦 Deliverable D-0016

## 文件

创建：

```text
docs/04-desktop/03-DesktopClassDesign.md
```

---

## Commit Message

```bash
git add .

git commit -m "docs(desktop): add desktop class design"

git push origin develop
```

---

# 📄 文档内容（直接复制）

````markdown
# AudioBridge Desktop Class Design

> Version: v1.0  
> Platform: Windows  
> Runtime: Java 21


# 1. Overview


This document defines the core Java classes of AudioBridge Desktop application.


The design follows:


- Single Responsibility Principle
- Dependency Injection
- Event Driven Architecture


---

# 2. Package Structure


```
io.audiobridge.desktop


├── application

├── session

├── network

├── audio

├── nativeapi

├── ui

├── config

└── common


```


---

# 3. Application Classes


## 3.1 AudioBridgeApplication


Location:


```
application

```


Responsibility:


JavaFX application entry point.


Definition:


```java
public class AudioBridgeApplication
        extends Application {


    @Override
    public void start(Stage stage);


}

```


Responsibilities:


- Start UI
- Initialize context
- Shutdown handling


---

# 3.2 ApplicationContext


Responsibility:


Application dependency container.


Example:


```java
public class ApplicationContext {


    private SessionManager sessionManager;


    private AudioPipeline audioPipeline;


    private AudioServer audioServer;


}

```


---

# 4. Network Classes


## 4.1 AudioServer


Package:


```
network

```


Responsibility:


Start Netty TCP server.


Interface:


```java
public class AudioServer {


    void start();


    void stop();


}

```


Lifecycle:


```
START

↓

LISTENING

↓

STOPPED

```


---

# 4.2 NetworkHandler


Responsibility:


Handle incoming packets.


```java
public class NetworkHandler
        extends SimpleChannelInboundHandler<Packet>{


}

```


Process:


```
Packet

↓

SessionManager

↓

AudioPipeline

```


---

# 4.3 ChannelManager


Responsibility:


Manage Netty channels.


Methods:


```java
Channel getChannel();


void close();

```


---

# 5. Session Classes


## 5.1 SessionManager


Core class.


Responsibilities:


- Create sessions
- Maintain state
- Handle lifecycle


Interface:


```java
public class SessionManager {


    Session create();


    void close();


}

```


---

# 5.2 AudioSession


Represents one Android connection.


Fields:


```java
public class AudioSession {


    String sessionId;


    Channel channel;


    SessionState state;


    AudioPipeline pipeline;


}

```


---

# 5.3 SessionState


Enum:


```java
public enum SessionState {


    CONNECTED,


    READY,


    STREAMING,


    CLOSED


}

```


---

# 6. Audio Classes


# 6.1 AudioPipeline


Core audio processing pipeline.


Flow:


```

Packet

↓

PCM

↓

Buffer

↓

Renderer


```


Interface:


```java
public class AudioPipeline {


    void start();


    void process(AudioPacket packet);


    void stop();


}

```


---

# 6.2 RingBuffer


Purpose:


Store PCM data.


Interface:


```java
public class RingBuffer {


    void write(byte[] data);


    int read(byte[] target);


    int available();


}

```


Requirements:


- Thread safe
- No blocking audio thread


---

# 6.3 JitterBuffer


Purpose:


Smooth network jitter.


Interface:


```java
public class JitterBuffer {


    void offer(AudioPacket packet);


    AudioPacket poll();


}

```


---

# 7. Renderer Classes


## 7.1 AudioRenderer


Interface:


```java
public interface AudioRenderer {


    void start();


    void render(byte[] pcm);


    void stop();


}

```


---

# 7.2 WasapiRenderer


Implementation:


```
audio.renderer

```


Responsibilities:


- Open WASAPI device
- Write PCM
- Manage buffer


Interface:


```java
public class WasapiRenderer
        implements AudioRenderer{


}

```


---

# 8. Native Classes


## 8.1 WasapiClient


JNA wrapper.


Responsibilities:


- Initialize COM
- Connect audio endpoint


Example:


```java
public class WasapiClient {


    void initialize();


    void release();


}

```


---

# 8.2 WasapiDevice


Represents audio output device.


Fields:


```java
String id;

String name;

```


---

# 9. Configuration Classes


## ApplicationConfig


```java
public class ApplicationConfig {


    NetworkConfig network;


    AudioConfig audio;


}

```


---

# AudioConfig


```java
public class AudioConfig {


    int sampleRate;


    int channels;


    int bufferSize;


}

```


---

# 10. Event System


Modules communicate through events.


Example:


```

Network

 |

 v


AudioEventBus


 |

 v


UI


```


---

# 11. Main Runtime Flow


Startup:


```

AudioBridgeApplication

        |

ApplicationContext

        |

AudioServer

        |

SessionManager

        |

AudioPipeline

        |

WasapiRenderer


```


---

# 12. Dependency Rules


Allowed:


```

UI

 ↓

Application

 ↓

Session

 ↓

Audio


```


Forbidden:


```
Network

 ↓

WASAPI

```


Network only sends data.


---

# 13. Thread Rules


|Class|Thread|
|-|-|
|JavaFX|UI|
|AudioServer|Netty|
|SessionManager|Event|
|AudioPipeline|Audio|
|WasapiRenderer|Audio|


---

# 14. Future Extension


Possible classes:


```
OpusDecoder

UdpTransport

MultiRoomSession

DeviceSynchronizer

```


---

# End


This document defines the Desktop core class architecture.
````

---

# ✅ 验收清单

创建：

```text
docs/04-desktop/03-DesktopClassDesign.md
```

确认：

* [ ] 核心类已经确定
* [ ] 包结构确定
* [ ] 方法职责明确
* [ ] 后续编码有依据

提交：

```bash
git add .

git commit -m "docs(desktop): add desktop class design"

git push origin develop
```

---

# 下一阶段 D-0017

下一篇进入真正编码前最后一个设计：

```text
docs/04-desktop/04-DesktopStartupSequence.md
```

设计：

## Desktop启动流程

包括：

### JavaFX启动

↓

### Spring式Context初始化

↓

### Netty Server启动

↓

### WASAPI初始化

↓

### 等待Android连接

同时确定：

启动代码最终会类似：

```java
public void start(Stage stage){

    context.initialize();

    audioServer.start();

    renderer.start();

    showUI();

}
```

完成 D-0017 后：

我们就正式开始创建：

```
desktop-app
    |
    src/main/java
```

第一批 Java 文件。

下一阶段会开始真正写代码：

1. `protocol` 模块代码
2. `desktop` 模块代码
3. Netty Server
4. RingBuffer
5. WASAPI接口

继续推进。
