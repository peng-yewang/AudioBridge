# AudioBridge Desktop Class Design

> Version: v1.0
> Platform: Windows
> Runtime: Java 21

> This is a target class design, not an inventory of existing classes. Current implemented classes and gaps are tracked in `docs/00-project/01-CurrentStatus.md`.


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
