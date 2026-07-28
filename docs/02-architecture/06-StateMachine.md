# AudioBridge State Machine

> Desktop Audio Core status: session state machine implemented
> Last updated: 2026-07-28

## 1. State ownership

`AudioSession` exclusively owns Desktop connection/session state. Other code
can observe `state()` and immutable metrics, but no state setter exists. Packet
handlers call event methods instead of assigning states.

```java
public enum SessionState {
    CONNECTED,
    NEGOTIATING,
    READY,
    STREAMING,
    CLOSING,
    CLOSED,
    FAILED
}
```

## 2. State flow

```mermaid
stateDiagram-v2
    [*] --> CONNECTED: channelActive
    CONNECTED --> NEGOTIATING: HANDSHAKE_RECEIVED
    NEGOTIATING --> READY: HANDSHAKE_ACCEPTED
    READY --> STREAMING: first valid AUDIO_RECEIVED
    STREAMING --> STREAMING: valid AUDIO_RECEIVED
    CONNECTED --> CLOSING: CLOSE_REQUESTED
    NEGOTIATING --> CLOSING: CLOSE_REQUESTED
    READY --> CLOSING: CLOSE_REQUESTED
    STREAMING --> CLOSING: CLOSE_REQUESTED
    CLOSING --> CLOSED: CHANNEL_INACTIVE
    CONNECTED --> FAILED: PROTOCOL_ERROR / PIPELINE_ERROR
    NEGOTIATING --> FAILED: PROTOCOL_ERROR / PIPELINE_ERROR
    READY --> FAILED: PROTOCOL_ERROR / PIPELINE_ERROR
    STREAMING --> FAILED: PROTOCOL_ERROR / PIPELINE_ERROR
```

Direct `CHANNEL_INACTIVE` first applies the close-request transition and then
finishes in `CLOSED`. `FAILED` remains the terminal state after a failed channel
becomes inactive so the failure reason remains observable.

## 3. Events and rules

Implemented events include:

- `HANDSHAKE_RECEIVED`
- `HANDSHAKE_ACCEPTED`
- `AUDIO_RECEIVED`
- `HEARTBEAT_RECEIVED`
- `CONTROL_IGNORED`
- `CLOSE_REQUESTED`
- `CHANNEL_INACTIVE`
- `PROTOCOL_ERROR`
- `PIPELINE_ERROR`

Rules:

- Only the first handshake in `CONNECTED` is legal.
- Audio before `READY`, a repeated handshake, incompatible format, and control
  in an illegal state are protocol errors.
- The first valid audio packet changes `READY` to `STREAMING`.
- Heartbeats update activity for a live session without changing state.
- A syntactically valid but unsupported control in `READY` or `STREAMING` is
  warned, counted, and ignored without closing the connection.
- Decoder-detected malformed control is a protocol error and closes the channel.
- `CLOSED` and `FAILED` stop the pipeline; repeated cleanup is harmless.

## 4. Error classification

Peer ordering/format errors and corrupted frames increment the protocol-error
metric. Unexpected pipeline/handler failures increment the pipeline-error
metric. Both store the first clear reason, stop the pipeline, enter `FAILED`,
and lead the network handler to close the channel.

Application, reconnection, playback-device, and Android capture state machines
remain future work and must not be inferred from this implemented Desktop
session state.
