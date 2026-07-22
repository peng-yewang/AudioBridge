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
