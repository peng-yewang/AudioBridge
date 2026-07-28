# AudioBridge Desktop Module Design

> Version: v1.0
> Platform: Windows
> Runtime: Java 21

> This is a target module design. JavaFX, audio, native, configuration and most session components are not implemented yet; see `docs/00-project/01-CurrentStatus.md`.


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
