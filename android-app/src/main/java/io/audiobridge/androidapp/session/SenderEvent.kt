package io.audiobridge.androidapp.session

sealed interface SenderEvent {
    data object StartRequested : SenderEvent

    data object ServiceStarted : SenderEvent

    data object TcpConnected : SenderEvent

    data object HandshakeAccepted : SenderEvent

    data object StopRequested : SenderEvent

    data object ProjectionRevoked : SenderEvent

    data object CleanupCompleted : SenderEvent

    data class TerminalFailure(
        val category: SenderFailureCategory,
        val message: String,
        val cause: Throwable?,
    ) : SenderEvent
}

enum class SenderFailureCategory {
    PERMISSION,
    CAPTURE_CAPABILITY,
    CONNECTION,
    HANDSHAKE_REJECTION,
    PROTOCOL,
    UNEXPECTED_INTERNAL,
}
