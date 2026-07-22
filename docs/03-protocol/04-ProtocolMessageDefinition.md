# AudioBridge Protocol Message Definition

> Version: v1.0  
> Status: Draft  
> Last Updated: 2026-07-22


# 1. Overview


This document defines all message structures used by AudioBridge Protocol v1.0.


Messages include:


- Discovery Message
- Handshake Message
- Audio Message
- Heartbeat Message
- Control Message
- Disconnect Message


---

# 2. Message Format


Every message consists of:


```
Packet Header

+

Message Payload

```


Header definition:

See:

```
02-PacketStructure.md
```


---

# 3. Discovery Message


## Purpose


Discover available AudioBridge receivers.


Transport:


```
UDP Broadcast
```


---

# 3.1 Discovery Request


Packet Type:


```
0x01
```


Payload:


```
+----------------+
| clientVersion |
+----------------+
| deviceName    |
+----------------+

```


Field definition:


|Field|Type|Size|
|-|-|-|
|clientVersion|string|variable|
|deviceName|string|variable|


---

# 3.2 Discovery Response


Payload:


```
+----------------+
| deviceId       |
+----------------+
| deviceName     |
+----------------+
| ip             |
+----------------+
| port           |
+----------------+
| version        |
+----------------+

```


---

# 4. Handshake Message


## Purpose


Establish audio session parameters.


Packet Type:


```
0x02
```


---

# 4.1 Handshake Request


Payload:


```
+----------------+
| version        |
+----------------+
| sampleRate     |
+----------------+
| channels       |
+----------------+
| bitDepth       |
+----------------+
| capability     |
+----------------+

```


Java model:


```java
public class HandshakeRequest {


    int version;


    int sampleRate;


    byte channels;


    byte bitDepth;


    int capability;


}

```


---

# 4.2 Handshake Response


Payload:


```
accepted

serverVersion

capabilities

```


Model:


```java
public class HandshakeResponse {


    boolean accepted;


    int version;


    int capabilities;


}

```


---

# 5. Audio Message


## Purpose


Transmit PCM audio.


Packet Type:


```
0x03
```


This is the most frequent message.


---

# 5.1 Audio Payload


Structure:


```
+----------------+
| sampleRate     |
+----------------+
| channels       |
+----------------+
| frameDuration  |
+----------------+
| pcmLength      |
+----------------+
| pcmData        |
+----------------+

```


---

# 5.2 Field Definition


|Field|Type|Size|
|-|-|-|
|sampleRate|int|4|
|channels|byte|1|
|frameDuration|short|2|
|pcmLength|int|4|
|pcmData|byte[]|variable|


---

# 5.3 Example


Default:


```
sampleRate:

48000


channels:

2


duration:

20ms


pcmLength:

3840


```


---

# 6. Heartbeat Message


Packet Type:


```
0x04
```


Purpose:


Maintain connection.


---

Payload:


```
timestamp

```


Model:


```java
public class HeartbeatMessage {


    long timestamp;


}

```


---

# 7. Control Message


Packet Type:


```
0x05
```


Purpose:


Remote control session.


---

Commands:


|Value|Command|
|-|-|
|1|START|
|2|STOP|
|3|PAUSE|
|4|RESUME|


---

Payload:


```
command

```


Model:


```java
public class ControlMessage {


    byte command;


}

```


---

# 8. Disconnect Message


Packet Type:


```
0x06
```


Payload:


```
reason

```


Reasons:


|Value|Meaning|
|-|-|
|1|User close|
|2|Network error|
|3|Protocol error|


---

# 9. Capability Flags


Handshake capability field:


Bit:


|Bit|Feature|
|-|-|
|0|PCM|
|1|Opus|
|2|FLAC|
|3|Multi Device|


Version 1.0:


Supported:

```
PCM only

```


---

# 10. Message Version Compatibility


Receiver behavior:


Unknown field:


```
Ignore

```


Unknown message:


```
Reject

```


Older version:


```
Use common fields

```


---

# 11. Message Validation


Before processing:


Check:


- Header valid
- Type valid
- Payload length valid
- Required fields exist


---

# 12. Message Lifecycle


Example:


```
Discovery

↓

Handshake

↓

Audio

↓

Heartbeat

↓

Disconnect

```


---

# 13. Future Messages


Reserved:


```
0x07

CODEC_NEGOTIATION


0x08

SYNC


0x09

DEVICE_GROUP


```


---

# End


This document defines all AudioBridge Protocol messages.
