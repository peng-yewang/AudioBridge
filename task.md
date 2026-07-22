很好，我们继续。

目前 AudioBridge 架构阶段已经进入收尾。

当前完成：

| Deliverable | 内容                                  | 状态 |
| ----------- | ----------------------------------- | -- |
| D-0001      | Project Vision                      | ✅  |
| D-0002      | Software Requirements Specification | ✅  |
| D-0003      | System Architecture                 | ✅  |
| D-0004      | Gradle Multi Module Skeleton        | ✅  |
| D-0005      | Thread Model                        | ✅  |
| D-0006      | Network Architecture                | ✅  |
| D-0007      | Audio Pipeline                      | ✅  |

今天进入：

# **状态机设计（State Machine Design）**

这一篇非常重要。

为什么？

因为 AudioBridge 是一个**长期运行的实时系统**。

它不是：

```text
点击按钮
执行方法
结束
```

而是：

```text
启动

↓

发现设备

↓

建立连接

↓

传输

↓

网络异常

↓

恢复

↓

继续播放
```

如果没有明确状态机，后面代码一定会出现：

* if 嵌套越来越深
* 重连逻辑混乱
* UI 状态和业务状态不一致
* 异常恢复困难

所以我们现在先定义状态模型。

---

# 📦 Deliverable D-0008

## Milestone

```text
M2 - Architecture Design
```

## 文件

```text
docs/02-architecture/06-StateMachine.md
```

## Commit Message

```bash
docs(architecture): add system state machine design
```

---

# 📄 文档内容（可直接复制）

````markdown
# AudioBridge State Machine Design

> Version: v1.0  
> Status: Draft  
> Last Updated: 2026-07-22


# 1. Overview

This document defines the state machines used by AudioBridge.

The system contains several independent state machines:

- Application State
- Connection State
- Audio Session State
- Playback State
- Error Recovery State


The purpose is to provide predictable lifecycle management.


---

# 2. Design Principles


## 2.1 Explicit State

All important lifecycle changes must be represented by explicit states.


Bad:


```java
if(connection != null && playing)
```


Good:


```java
ConnectionState.STREAMING
```


---

## 2.2 State Transition Only

State changes must happen through controlled transitions.


Example:


```
CONNECTED

        |

        v


STREAMING

```


No module can directly modify another module state.


---

# 3. Application State Machine


```mermaid
stateDiagram-v2


[*] --> STARTING


STARTING --> READY


READY --> DISCOVERING


DISCOVERING --> READY


READY --> STOPPING


STOPPING --> STOPPED


STOPPED --> [*]

```

---

# 4. Application States


## STARTING


Application initialization.


Tasks:

- Load configuration
- Initialize modules
- Prepare services


---

## READY


System ready.


Can:

- Discover devices
- Connect


---

## DISCOVERING


Searching available devices.


---

## STOPPING


Release resources.


---

## STOPPED


Application terminated.


---

# 5. Connection State Machine


```mermaid
stateDiagram-v2


[*] --> DISCONNECTED


DISCONNECTED --> CONNECTING


CONNECTING --> CONNECTED


CONNECTED --> AUTHENTICATING


AUTHENTICATING --> READY


READY --> STREAMING


STREAMING --> RECONNECTING


RECONNECTING --> CONNECTING


CONNECTING --> DISCONNECTED


STREAMING --> DISCONNECTED


```


---

# 6. Connection States


## DISCONNECTED


No active session.


---

## CONNECTING


TCP connection establishing.


---

## CONNECTED


TCP established.


Waiting for handshake.


---

## AUTHENTICATING


Exchange protocol information.


Verify:

- Version
- Capability


---

## READY


Connection available.

No audio stream.


---

## STREAMING


Audio transmission active.


---

## RECONNECTING


Temporary failure recovery.


---

# 7. Audio Session State Machine


```mermaid
stateDiagram-v2


[*] --> IDLE


IDLE --> PREPARING


PREPARING --> CAPTURING


CAPTURING --> BUFFERING


BUFFERING --> PLAYING


PLAYING --> PAUSED


PAUSED --> PLAYING


PLAYING --> STOPPING


STOPPING --> IDLE


```


---

# 8. Audio States


## IDLE


No audio session.


---

## PREPARING


Initialize:

- Audio capture
- Buffer
- Network


---

## CAPTURING


Android:

AudioRecord active.


---

## BUFFERING


Waiting for enough data.


Purpose:

Avoid startup glitches.


---

## PLAYING


Normal playback.


---

## PAUSED


Audio temporarily stopped.


---

## STOPPING


Release audio resources.


---

# 9. Playback State Machine


Desktop only.


```mermaid
stateDiagram-v2


[*] --> STOPPED


STOPPED --> STARTING


STARTING --> RUNNING


RUNNING --> BUFFER_EMPTY


BUFFER_EMPTY --> RUNNING


RUNNING --> STOPPED


```


---

# 10. Buffer State


```mermaid
stateDiagram-v2


EMPTY


EMPTY --> NORMAL


NORMAL --> FULL


FULL --> NORMAL


NORMAL --> EMPTY


```


---

# 11. Buffer Handling


## Empty


Cause:

Network delay.


Action:


Insert silence frame.


---

## Normal


Normal operation.


---

## Full


Cause:

Network faster than playback.


Action:


Drop oldest packets.


---

# 12. Error State


```mermaid
stateDiagram-v2


[*] --> NORMAL


NORMAL --> WARNING


WARNING --> RECOVERING


RECOVERING --> NORMAL


RECOVERING --> FAILED


FAILED --> [*]


```


---

# 13. Error Handling Rules


## Network Error


Flow:


```
STREAMING

↓

RECONNECTING

↓

CONNECTING

↓

STREAMING

```


---

## Audio Error


Flow:


```
PLAYING

↓

STOPPING

↓

PREPARING

↓

PLAYING

```


---

# 14. State Event Model


State transition example:


```
Event:

ConnectionLost


Current:

STREAMING


Next:

RECONNECTING

```


Events:


| Event | Description |
|-|-|
| DeviceFound | Discovery result |
| ConnectSuccess | TCP connected |
| HandshakeSuccess | Protocol ready |
| AudioStart | Start stream |
| NetworkLost | Connection lost |
| BufferEmpty | Audio starvation |
| StopRequest | User stop |


---

# 15. Implementation Guidance


Recommended implementation:


```java
public interface StateMachine<S,E>{


    void dispatch(E event);


    S currentState();


}

```


Each module owns its state machine.


---

# 16. State Ownership


| State | Owner |
|-|-|
| Application | ApplicationManager |
| Connection | SessionManager |
| Audio | AudioSession |
| Playback | AudioRenderer |
| Buffer | BufferManager |


---

# 17. Future Extension


Future states may include:

- CONNECTING_SECURE
- DEVICE_AUTHENTICATED
- MULTI_CHANNEL_SYNC
- LOW_LATENCY_MODE


---

# End


This document defines AudioBridge lifecycle management.

All modules should implement lifecycle control according to this design.
````

---

# ✅ 验收清单

创建：

```text
docs/02-architecture/06-StateMachine.md
```

检查：

* [ ] 状态机 Mermaid 正常显示
* [ ] Connection 生命周期明确
* [ ] Audio 生命周期明确
* [ ] Buffer 状态明确

提交：

```bash
git add .

git commit -m "docs(architecture): add system state machine design"

git push origin develop
```

---

# 下一阶段 D-0009

下一篇：

```text
docs/02-architecture/07-SequenceDiagram.md
```

我们会设计**完整业务时序图**。

包括：

## 1. 设备发现流程

```text
Android
  |
  | UDP Broadcast
  |
Desktop
```

---

## 2. 建立连接流程

```text
Android

TCP Connect

Desktop

Handshake

Session Ready
```

---

## 3. 音频播放流程

```text
AudioRecord

↓

Packet

↓

Netty

↓

Decoder

↓

RingBuffer

↓

WASAPI
```

---

## 4. 断线恢复流程

```text
Network Lost

↓

Heartbeat Timeout

↓

Reconnect

↓

Resume
```

---

完成 D-0009 后，我们就可以进入：

> **Protocol RFC 设计阶段**

也就是正式定义：

```
protocol/

├── AudioPacket
├── HeartbeatPacket
├── ControlPacket
├── DiscoveryPacket
└── HandshakePacket
```

的数据结构。

这一步之后，代码开发会真正开始。继续推进。
