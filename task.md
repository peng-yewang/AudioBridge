很好，我们继续。

目前 AudioBridge 已经进入 **Protocol Design 的最后细化阶段**。

当前完成：

| Deliverable | 内容                      | 状态 |
| ----------- | ----------------------- | -- |
| D-0010      | Protocol Specification  | ✅  |
| D-0011      | Packet Structure Design | ✅  |
| D-0012      | Serialization Design    | ✅  |

现在我们要完成：

# D-0013 Protocol Message Definition

这一篇相当于：

> AudioBridge Protocol v1.0 的 RFC 消息定义

完成之后，`protocol` 模块就可以开始编码。

---

## 为什么需要这一篇？

前面我们定义了：

"有 Audio Packet"

但是代码需要知道：

Audio Packet 到底长什么样？

例如：

```java
AudioPacket {

    sequence

    timestamp

    sampleRate

    channels

    pcmData

}
```

这些必须固定。

否则：

Android 写一种格式：

```text
sampleRate
channels
pcm
```

Desktop 按：

```text
pcm
sampleRate
channels
```

读取。

结果就是：

声音乱码。

---

# 📦 Deliverable D-0013

## Milestone

```text
M3 - Protocol Design
```

## 文件

创建：

```text
docs/03-protocol/04-ProtocolMessageDefinition.md
```

---

## Commit Message

```bash
docs(protocol): add protocol message definition
```

---

# 📄 文档内容（可直接复制）

````markdown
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
````

---

# ✅ 验收清单

创建：

```text
docs/03-protocol/04-ProtocolMessageDefinition.md
```

检查：

* [ ] Discovery定义完成
* [ ] Handshake定义完成
* [ ] Audio消息完成
* [ ] Heartbeat完成
* [ ] Control完成
* [ ] Java模型可以直接映射

提交：

```bash
git add .

git commit -m "docs(protocol): add protocol message definition"

git push origin develop
```

---

# 🎯 下一阶段 D-0014

协议文档到这里基本完成。

下一步进入：

# M4 - Implementation Design

开始设计真实代码。

第一篇：

```text
docs/04-desktop/01-DesktopArchitecture.md
```

正式进入：

## Windows Desktop 端设计

包括：

* Java 21 工程结构
* JavaFX UI架构
* Netty Client/Server设计
* SessionManager
* AudioRenderer接口
* WASAPI JNI/JNA设计
* RingBuffer实现
* 配置系统

同时开始创建：

```text
desktop-app/src/main/java/io/audiobridge/desktop/
```

真正写代码。

---

到这里，AudioBridge 已经具备一个成熟开源项目的：

* 产品定义
* 需求
* 架构
* 协议

下一阶段开始进入**工程实现阶段**。继续推进。
