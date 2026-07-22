很好，我们继续。

目前 AudioBridge 已经进入 **协议设计阶段**。

当前完成：

| Deliverable | 内容                     | 状态 |
| ----------- | ---------------------- | -- |
| D-0001      | Project Vision         | ✅  |
| D-0002      | SRS                    | ✅  |
| D-0003      | System Architecture    | ✅  |
| D-0004      | Gradle Skeleton        | ✅  |
| D-0005      | Thread Model           | ✅  |
| D-0006      | Network Architecture   | ✅  |
| D-0007      | Audio Pipeline         | ✅  |
| D-0008      | State Machine          | ✅  |
| D-0009      | Sequence Diagram       | ✅  |
| D-0010      | Protocol Specification | ✅  |

现在进入：

# D-0011 Protocol Packet Structure Design

这一篇开始直接影响代码。

完成后，我们可以创建：

```text
protocol/src/main/java/io/audiobridge/protocol/
```

并实现：

```java
Packet
PacketHeader
AudioPacket
HeartbeatPacket
HandshakePacket
ControlPacket
```

---

# 📦 Deliverable D-0011

## Milestone

```text
M3 - Protocol Design
```

## 文件

创建：

```text
docs/03-protocol/02-PacketStructure.md
```

---

## Commit Message

```bash
docs(protocol): add packet structure design
```

---

# 📄 文档内容（可直接复制）

````markdown
# AudioBridge Packet Structure Design

> Version: v1.0  
> Status: Draft  
> Last Updated: 2026-07-22


# 1. Overview

This document defines the binary packet structure used by AudioBridge.

The protocol is designed for:

- High performance
- Low overhead
- Easy serialization
- Netty compatibility


All communication packets follow a unified structure.


---

# 2. Binary Layout


Every packet:


```
+----------------+
| Packet Header  |
| 24 bytes       |
+----------------+
| Payload        |
| Variable       |
+----------------+

```


---

# 3. Byte Order


AudioBridge uses:


```
BIG_ENDIAN
```


Reason:


- Network standard
- Java ByteBuffer default
- Easy interoperability


---

# 4. Packet Header


Header size:


```
24 bytes
```


Layout:


```

Offset  Size   Field

0       2      Magic

2       1      Version

3       1      Type

4       8      Sequence

12      8      Timestamp

20      4      PayloadLength


```


---

# 5. Packet Header Java Model


```java
public class PacketHeader {


    private short magic;


    private byte version;


    private byte type;


    private long sequence;


    private long timestamp;


    private int payloadLength;


}

```


---

# 6. Packet Interface


All packets implement:


```java
public interface Packet {


    PacketHeader header();


    byte[] encode();


}

```


---

# 7. Packet Type Enum


```java
public enum PacketType {


    DISCOVERY(0x01),


    HANDSHAKE(0x02),


    AUDIO(0x03),


    HEARTBEAT(0x04),


    CONTROL(0x05),


    DISCONNECT(0x06);


}

```


---

# 8. Audio Packet


Audio packet carries PCM frames.


Structure:


```
Header

+

PCM Data

```


---

# 9. Audio Packet Model


```java
public class AudioPacket {


    private PacketHeader header;


    private byte[] pcmData;


}

```


---

# 10. Audio Packet Size


Default:


Sample rate:

```
48000Hz
```


Channels:

```
2
```


Bit depth:

```
16bit
```


Frame:


```
20ms
```


Calculation:


```
48000

*

0.02

=

960 samples


960

*

2 channels

*

2 bytes


=

3840 bytes

```


Payload:


```
3840 bytes

```


Total packet:


```
24 + 3840

=

3864 bytes

```


---

# 11. Handshake Packet


Purpose:


Exchange capability information.


Payload:


```
Client Version

Sample Rate

Channels

Bit Depth

Capability Flags

```


Java model:


```java
public class HandshakePacket {


    private int sampleRate;


    private byte channels;


    private byte bitDepth;


}

```


---

# 12. Heartbeat Packet


Heartbeat contains:


```
timestamp

```


Model:


```java
public class HeartbeatPacket {


    private long timestamp;


}

```


---

# 13. Control Packet


Control packet:


Commands:


```java
public enum ControlCommand {


    START,


    STOP,


    PAUSE,


    RESUME


}

```


Model:


```java
public class ControlPacket {


    private ControlCommand command;


}

```


---

# 14. Serialization


All packets support:


```
Object

↓

ByteBuffer

↓

Byte Array

↓

Network

```


---

# 15. Encoder Design


Architecture:


```
Packet

↓

PacketEncoder

↓

ByteBuf

↓

TCP

```


Netty implementation:


```java
extends MessageToByteEncoder<Packet>

```


---

# 16. Decoder Design


Architecture:


```
TCP

↓

ByteBuf

↓

PacketDecoder

↓

Packet

```


Netty implementation:


```java
extends ByteToMessageDecoder

```


---

# 17. Decoder Rules


Decoder must:

1. Check Magic

2. Check Version

3. Read Header

4. Wait for complete Payload

5. Create Packet


---

# 18. Maximum Packet Size


Maximum:


```
64KB
```


Reason:


Prevent abnormal memory allocation.


---

# 19. Unknown Packet Handling


Unknown type:


Action:


```
Ignore packet

Log warning

Continue session

```


---

# 20. Packet Validation


Validation:


|Check|Action|
|-|-|
|Magic invalid|Drop|
|Version invalid|Close|
|Length invalid|Drop|
|Unknown type|Ignore|


---

# 21. Future Extension


Reserved:


```
0x10 - CODEC

0x11 - SYNC

0x12 - DEVICE_GROUP

```


---

# End


This document defines the binary packet structure of AudioBridge Protocol v1.0.
````

---

# ✅ 验收清单

创建：

```text
docs/03-protocol/02-PacketStructure.md
```

检查：

* [ ] Header 24 bytes
* [ ] 字节布局明确
* [ ] Java模型明确
* [ ] Netty Codec方向明确
* [ ] Audio Packet大小明确

提交：

```bash
git add .

git commit -m "docs(protocol): add packet structure design"

git push origin develop
```

---

# 下一阶段 D-0012

下一篇：

```text
docs/03-protocol/03-SerializationDesign.md
```

会进一步定义：

## 二进制序列化规范

包括：

### PacketEncoder

```java
Packet
 ↓
ByteBuffer
 ↓
Network Bytes
```

### PacketDecoder

```java
Network Bytes
 ↓
ByteBuffer
 ↓
Packet
```

以及：

* ByteBuffer使用规范
* Netty ByteBuf设计
* 粘包拆包处理
* 半包处理
* CRC校验（是否加入）
* 性能优化

完成 D-0012 后，我们就可以正式创建：

```text
protocol/
└── src/main/java/io/audiobridge/protocol
    ├── codec
    ├── packet
    ├── model
    └── serializer
```

然后开始写第一批 Java 代码。

继续推进。
