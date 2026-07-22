很好，我们继续。

目前 AudioBridge 已经进入 **协议工程化阶段**。

前面的文档解决了：

> "我们传什么"

这一篇解决：

> "这些数据如何稳定、高性能地在 Java / Netty 中转换成二进制流"

这一步非常重要，因为 TCP 是字节流：

```
发送方:

Packet对象

↓

Encoder

↓

byte[]

↓

TCP


接收方:

TCP byte[]

↓

Decoder

↓

Packet对象

```

如果序列化设计不好，会出现：

* TCP 粘包
* TCP 半包
* PCM 数据错位
* 长时间运行内存增长
* Decoder 阻塞

---

# 📦 Deliverable D-0012

## Milestone

```text
M3 - Protocol Design
```

## 文件

创建：

```text
docs/03-protocol/03-SerializationDesign.md
```

---

## Commit Message

```bash
docs(protocol): add serialization design
```

---

# 📄 文档内容（可直接复制）

````markdown
# AudioBridge Serialization Design

> Version: v1.0  
> Status: Draft  
> Last Updated: 2026-07-22


# 1. Overview


This document defines the serialization and deserialization mechanism of AudioBridge Protocol.


The serialization layer is responsible for converting:


```
Packet Object

        |

        v

Binary Data

        |

        v

Network Transport

```


and reverse:


```
Network Bytes

        |

        v

Packet Object

```


---

# 2. Design Goals


The serialization layer must provide:


- High performance
- Zero ambiguity
- Streaming support
- Partial packet handling
- Netty compatibility


---

# 3. Serialization Architecture


```mermaid
flowchart LR


A[Packet Object]

-->

B[Packet Encoder]

-->

C[ByteBuf]

-->

D[TCP Channel]


D

-->

E[Packet Decoder]

-->

F[Packet Object]

```

---

# 4. Serialization Format


AudioBridge uses binary serialization.


Not used:


- JSON
- XML
- Text protocol


Reason:


Audio streaming requires:

- Low overhead
- Low CPU usage
- Predictable size


---

# 5. Encoder Design


## Responsibility


PacketEncoder converts:


```
Packet

↓

ByteBuf

```


---

## Netty Implementation


```java
public class PacketEncoder
        extends MessageToByteEncoder<Packet> {


    @Override
    protected void encode(
            ChannelHandlerContext ctx,
            Packet packet,
            ByteBuf out) {


    }


}

```


---

# 6. Encoder Process


Steps:


```
1. Write Magic

2. Write Version

3. Write Type

4. Write Sequence

5. Write Timestamp

6. Write Payload Length

7. Write Payload

```


---

# 7. Decoder Design


## Responsibility


Convert:


```
ByteBuf

↓

Packet

```


---

## Netty Implementation


```java
public class PacketDecoder
        extends ByteToMessageDecoder {


}

```


---

# 8. TCP Stream Problem


TCP does not preserve message boundaries.


Example:


Sender:


```
Packet A

Packet B

```


Receiver may get:


```
A+B


```

or:


```
A part

B part

```


Therefore decoder must handle:


- Sticky packet
- Half packet


---

# 9. Decoder Strategy


AudioBridge uses:


```
Length Field Based Decoder

```


Process:


```
Read Header

↓

Get Payload Length

↓

Wait Until Complete

↓

Decode Packet


```


---

# 10. Frame Decoder


Netty:


```java
LengthFieldBasedFrameDecoder

```


Configuration:


```java
maxFrameLength:

65536


lengthFieldOffset:

20


lengthFieldLength:

4

```


---

# 11. Packet Decoding Flow


```mermaid
flowchart TD


A[TCP Bytes]


-->

B[Read Header]


-->

C[Validate Magic]


-->

D[Read Payload Length]


-->

E[Wait Complete]


-->

F[Decode Payload]


-->

G[Create Packet]


```

---

# 12. ByteBuffer Rules


All numeric values:


```
BIG_ENDIAN

```


Example:


```java
buffer.order(
ByteOrder.BIG_ENDIAN
);

```


---

# 13. Payload Serialization


Different packets have different payload formats.


Example:


## Audio Packet


```
PCM bytes

```


No additional encoding.


---

## Heartbeat


```
timestamp(long)

```


---

## Control


```
command(byte)

```


---

# 14. Audio Packet Optimization


Audio packets are high frequency.


Requirements:


- Avoid object creation
- Avoid copy
- Direct buffer preferred


Future:


```
Netty ByteBuf

↓

Direct Memory

```


---

# 15. Memory Management


Rules:


## Encoder


Must release:

```
temporary buffer

```


## Decoder


Must avoid:

```
large allocation

```


---

# 16. Validation


Decoder validates:


| Field | Check |
|-|-|
| Magic | Must match |
| Version | Supported |
| Type | Known |
| Length | Valid |


---

# 17. Error Handling


Invalid packet:


```
Drop packet

Log

Continue connection

```


Fatal protocol error:


```
Close channel

```


---

# 18. Performance Requirements


Target:


| Item | Requirement |
|-|-|
| Encode latency | <1ms |
| Decode latency | <1ms |
| Memory allocation | Minimal |
| Packet loss | 0 |


---

# 19. Testing Strategy


Serialization tests:


```
Packet

↓

Encode

↓

Decode

↓

Compare

```


Example:


```
AudioPacket

↓

Bytes

↓

AudioPacket


equals

```


---

# 20. Future Extension


Possible improvements:


- Compression
- Encryption
- CRC32
- Zero-copy transfer
- UDP frame protocol


---

# End


This document defines AudioBridge serialization architecture.
````

---

# ✅ 验收清单

创建：

```text
docs/03-protocol/03-SerializationDesign.md
```

检查：

* [ ] Encoder流程明确
* [ ] Decoder流程明确
* [ ] TCP粘包解决方案明确
* [ ] Netty实现方向明确
* [ ] Audio高频优化明确

提交：

```bash
git add .

git commit -m "docs(protocol): add serialization design"

git push origin develop
```

---

# 下一阶段 D-0013

下一篇：

```text
docs/03-protocol/04-ProtocolMessageDefinition.md
```

这一篇会定义所有消息的**正式结构**。

类似 RFC：

例如：

## AudioPacket

```text
Header

Payload:

+----------------+
| sampleRate     |
+----------------+
| channels       |
+----------------+
| pcmLength      |
+----------------+
| pcmData        |
+----------------+
```

## HandshakePacket

```text
Client:

version
audioFormat
capabilities


Server:

accepted
serverVersion
features
```

并最终映射到：

```text
protocol/src/main/java/io/audiobridge/protocol/message
```

下一篇完成后，我们就可以开始真正创建 protocol 模块代码。

继续推进。
