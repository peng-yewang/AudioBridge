# AudioBridge State Machine

> Desktop Session and Android Sender state machines: implemented
> Last updated: 2026-08-13

## 1. State ownership

`AudioSession` exclusively owns Desktop connection/session state:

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

Other components call event methods and observe immutable snapshots; there is
no public state setter.

## 2. State flow

```mermaid
stateDiagram-v2
    [*] --> CONNECTED: channelActive
    CONNECTED --> NEGOTIATING: legal HANDSHAKE
    NEGOTIATING --> READY: native renderer readiness succeeds
    NEGOTIATING --> FAILED: protocol/pipeline or native startup/readiness error
    READY --> STREAMING: first valid AUDIO
    STREAMING --> STREAMING: valid AUDIO
    CONNECTED --> CLOSING: close requested
    NEGOTIATING --> CLOSING: close requested
    READY --> CLOSING: close requested
    STREAMING --> CLOSING: close requested
    CLOSING --> CLOSED: channel inactive
    CONNECTED --> FAILED: protocol/pipeline error
    READY --> FAILED: protocol/pipeline/runtime renderer error
    STREAMING --> FAILED: protocol/pipeline/runtime renderer error
```

Direct `CHANNEL_INACTIVE` first applies close-request semantics and then ends in
`CLOSED`. A failed channel remains `FAILED` after inactivity so the first
failure reason remains observable.

## 3. Asynchronous handshake readiness

Only the first handshake in `CONNECTED` is legal. Format validation accepts
only 48000 Hz, two channels, and 16-bit PCM. An unsupported format immediately
produces `UNSUPPORTED_AUDIO_FORMAT`, transitions to `FAILED`, and closes after
the response write.

A legal-format handshake starts the Pipeline and renderer, records its request
sequence, and remains in `NEGOTIATING` with a readiness future. Production
renderer readiness completes only after the renderer thread has opened,
primed, and successfully started the native `IAudioClient3` stream. Therefore:

- no handshake response is sent while native start is pending;
- successful readiness transitions to `READY` and sends `ACCEPTED`;
- open/prime/start failure transitions to `FAILED`, sends `SERVER_ERROR`, and
  closes after the response write;
- a stale readiness completion after close or replacement is ignored.

The future may complete on the renderer thread, but `AudioChannelHandler` posts
`completeHandshake` and response writing back to the Channel EventLoop.

## 4. Runtime and protocol failures

- Audio before `READY`, repeated handshake, incompatible audio metadata,
  non-20 ms duration, non-3,840-byte PCM payload, and control in an illegal
  state are protocol failures. Such AUDIO never reaches the RingBuffer; the
  Session enters `FAILED` and the handler closes the Channel.
- The first valid audio packet transitions `READY -> STREAMING`.
- Heartbeats update activity for a live Session without changing state.
- A syntactically valid but unsupported control in `READY`/`STREAMING` is
  counted and ignored.
- Malformed frames and unknown wire versions fail in the decoder and receive no
  handshake response.
- Native failure after `ACCEPTED` is a Pipeline error. The renderer reports it
  to `SessionManager`, which hands it to the owning EventLoop; the Session moves
  to `FAILED`, is removed, and its Channel closes. No second handshake response
  is sent for runtime failure.

`CLOSED` and `FAILED` stop the renderer and Pipeline idempotently. Renderer stop
is asynchronous; application shutdown alone waits for aggregate completion.

## 5. Response policy

| Status | State/result | Channel policy |
|---|---|---|
| `ACCEPTED` | Native start committed; `READY` | Keep open; AUDIO may follow. |
| `UNSUPPORTED_AUDIO_FORMAT` | `FAILED` | Flush response, then close. |
| `INVALID_STATE` | `FAILED` | Flush response, then close. |
| `SERVER_ERROR` | Pipeline/native startup failed; `FAILED` | Flush response, then close. |

Decoder failures, outbound response-write failures, and unexpected handler
failures use fail-and-close cleanup. Network code never calls the native audio
API directly.

## 6. Android sender state machine

The Android foreground-service session owns a separate event-driven state
machine:

```text
IDLE -> STARTING -> CONNECTING -> NEGOTIATING -> STREAMING
           \            \            \              \
            +------------- terminal failure ----------> FAILED
            +------------- stop/revocation -----------> STOPPING -> STOPPED
```

`START_REQUESTED`, `SERVICE_STARTED`, `TCP_CONNECTED`,
`HANDSHAKE_ACCEPTED`, stop/revocation, terminal failure, and cleanup-completed
events are the only mutation surface. There is no public state setter. The first
terminal stop/failure decision wins; later cleanup failures are suppressed or
reported without replacing it. `CleanupCompleted` becomes `STOPPED` only after
blocking resources and workers have actually terminated.

The implementation emits `TcpConnected` just before entering the combined
blocking `connectAndNegotiate()` operation. Consequently, the visible
`NEGOTIATING` state currently covers both TCP connection and handshake wait;
this is a documented Minor observability limitation, not proof that the socket
has already connected.

Only a valid, correlated 15-byte `HANDSHAKE_RESPONSE(ACCEPTED)` with canonical
48,000/2/16 server format permits `NEGOTIATING -> STREAMING`. Capture starts
after that transition and no AUDIO is sent earlier. Rejection, timeout, EOF,
wrong response type/correlation/format, malformed response, capture failure, or
socket failure is terminal. There is no reconnect state.

The media-projection service accepts exactly one valid START claim, enters
foreground only for that claim, registers the projection callback before
capture, and returns `START_NOT_STICKY`. STOP, projection revocation, destruction,
and repeated cleanup converge on one idempotent teardown. The consent token is
one-use process data and is not persisted/replayed.

## 7. Deferred state machines

Automatic reconnection, heartbeat timeout/acknowledgement, device selection and
hot switching, native retry/fallback, JavaFX, and UDP Discovery remain future
work and must not be inferred from either implemented state machine.
