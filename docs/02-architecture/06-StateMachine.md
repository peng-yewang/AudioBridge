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
