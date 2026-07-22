# AudioBridge Thread Model Design

> Version: v1.0  
> Status: Draft  
> Last Updated: 2026-07-22


# 1. Overview

AudioBridge is a real-time audio transmission system.

Unlike ordinary network applications, audio systems have strict timing requirements.

The architecture must separate:

- Network processing
- Audio buffering
- Audio rendering
- UI operations

No blocking operation is allowed inside the audio rendering thread.


---

# 2. Design Goals

The thread model must provide:

- Low latency
- Stable playback
- Network jitter tolerance
- Independent UI
- Predictable resource usage


---

# 3. Desktop Thread Architecture


```mermaid
flowchart LR


UI["JavaFX UI Thread"]

Network["Netty EventLoop"]

Decoder["Packet Decoder Thread"]

Buffer["Audio Ring Buffer"]

Audio["Audio Render Thread"]

WASAPI["WASAPI Callback"]



UI --> Network

Network --> Decoder

Decoder --> Buffer

Buffer --> Audio

Audio --> WASAPI

```


---

# 4. Desktop Thread Responsibilities


## 4.1 JavaFX UI Thread


Responsibility:

- User interaction
- Device display
- Settings modification
- Status monitoring


Forbidden:

- Network operation
- Audio processing
- File IO


---

## 4.2 Netty EventLoop


Responsibility:

- TCP connection
- Packet receiving
- Heartbeat


Characteristics:

- Event driven
- Non blocking


Forbidden:

- Audio decoding
- UI update directly


---

## 4.3 Packet Decoder Thread


Responsibility:

- Validate packet
- Decode header
- Extract PCM payload


Input:

Network packet


Output:

Audio Frame


---

## 4.4 Audio Ring Buffer


Responsibility:

Absorb network jitter.


Example:


```
Network

packet

packet

delay

packet


        ↓


Ring Buffer


        ↓


constant audio stream

```


---

## 4.5 Audio Render Thread


Responsibility:

Provide continuous PCM data to audio backend.


Requirements:

- High priority
- No blocking
- No memory allocation


Forbidden:

- Network access
- Logging
- UI update


---

# 5. Android Thread Architecture


```mermaid
flowchart LR


UI["Compose UI"]

Service["Foreground Service"]

Capture["Audio Capture Thread"]

Encoder["Packet Encoder"]

Network["Network Thread"]


UI --> Service

Service --> Capture

Capture --> Encoder

Encoder --> Network

```


---

# 6. Android Thread Responsibilities


## UI Thread


Responsible:

- Device selection
- Connection control


---

## Foreground Service


Responsible:

- Keep audio capture alive
- Manage lifecycle


---

## Audio Capture Thread


Responsible:

- AudioRecord
- PCM reading


Requirements:

- Stable sampling interval
- Low latency


---

## Network Thread


Responsible:

- Packet transmission
- Heartbeat


---

# 7. Thread Communication Model


All thread communication uses asynchronous queues.


Example:


```
Network Thread

        |

        v


BlockingQueue<AudioPacket>


        |

        v


Audio Thread

```


No direct method call across threads.


---

# 8. Thread Safety Rules


## Rule 1

Audio thread must never wait.


Bad:

```java
queue.take();
```


Good:

```java
queue.poll();
```


---

## Rule 2

No object allocation inside audio callback.


Bad:

```java
new byte[];
```


Good:

Use preallocated buffers.


---

## Rule 3

UI updates must use event dispatch.


Example:


```
Audio Thread

      |

      v

Event Bus

      |

      v

JavaFX Thread

```


---

# 9. Buffer Strategy


AudioBridge uses multiple buffering layers.


```
TCP Buffer

↓

Packet Queue

↓

Jitter Buffer

↓

Audio Ring Buffer

↓

WASAPI Buffer

```


Each layer solves different problems.


---

# 10. Latency Target


Target:


| Component | Target |
|-|-|
| Network | 5-20ms |
| Jitter Buffer | 20ms |
| Audio Buffer | 10ms |
| Total | <50ms |


---

# 11. Error Handling


Network interruption:


```
Network Lost

↓

Heartbeat Timeout

↓

Connection State Changed

↓

Reconnect

↓

Resume Playback

```


Audio starvation:


```
Ring Buffer Empty

↓

Insert Silence Frame

↓

Continue Playback

```


---

# 12. Thread Naming Convention


Desktop:


```
AB-Netty-Worker

AB-Decoder

AB-Audio-Render

AB-Heartbeat

```


Android:


```
AB-Capture

AB-Network

AB-Heartbeat

```


---

# 13. Future Optimization


Future versions may introduce:


- Virtual Threads
- Lock-free Queue
- Native audio callback
- Real-time scheduler


However, Version 1.0 prioritizes stability.


---

# End

This document defines the thread architecture of AudioBridge.

All implementations must follow this model.
