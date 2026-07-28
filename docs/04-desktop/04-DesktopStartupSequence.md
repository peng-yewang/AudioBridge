# AudioBridge Desktop Startup Sequence Design

> Version: v1.0
> Platform: Windows
> Runtime: Java 21

> This document describes the eventual JavaFX/audio startup sequence. The current entry point starts only the headless Netty server and shutdown hook; see `docs/00-project/01-CurrentStatus.md`.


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
