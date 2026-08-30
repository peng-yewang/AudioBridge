package io.audiobridge.androidapp.network

import io.audiobridge.protocol.message.HandshakeResponseStatus
import java.io.IOException

class TransportException(
    val kind: Kind,
    message: String,
    cause: Throwable? = null,
    val rejectionStatus: HandshakeResponseStatus? = null,
) : IOException(message, cause) {
    enum class Kind {
        NETWORK,
        PROTOCOL,
        NEGOTIATION_REJECTED,
        STATE,
    }
}
