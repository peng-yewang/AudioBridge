# AudioBridge Desktop Architecture Design

> Version: v1.0
> Platform: Windows
> Runtime: Java 21

> This document describes the target Desktop architecture. The audited current implementation is a headless Netty receiver only; see `docs/00-project/01-CurrentStatus.md`.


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
