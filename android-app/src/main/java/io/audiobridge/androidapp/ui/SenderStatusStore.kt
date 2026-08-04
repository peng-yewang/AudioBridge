package io.audiobridge.androidapp.ui

import io.audiobridge.androidapp.session.SenderSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TransportConfigInput(
    val host: String,
    val port: Int,
)

object SenderInput {
    fun parse(host: String, port: String): Result<TransportConfigInput> =
        runCatching {
            val normalizedHost = host.trim()
            require(normalizedHost.isNotEmpty()) { "Host must not be blank" }

            val parsedPort = port.trim().toIntOrNull()
            require(parsedPort != null && parsedPort in 1..65535) {
                "Port must be between 1 and 65535"
            }

            TransportConfigInput(normalizedHost, parsedPort)
        }
}

enum class SenderStatus {
    Idle,
    InvalidInput,
    CaptureNotActive,
}

class SenderStatusStore {
    private val mutableStatus = MutableStateFlow(SenderStatus.Idle)
    val status: StateFlow<SenderStatus> = mutableStatus.asStateFlow()

    private val mutableSnapshot = MutableStateFlow(SenderSnapshot.idle())
    val snapshot: StateFlow<SenderSnapshot> = mutableSnapshot.asStateFlow()

    fun publish(snapshot: SenderSnapshot) {
        mutableSnapshot.value = snapshot
    }

    fun start(host: String, port: String) {
        mutableStatus.value =
            if (SenderInput.parse(host, port).isSuccess) {
                SenderStatus.CaptureNotActive
            } else {
                SenderStatus.InvalidInput
            }
    }

    fun stop() {
        mutableStatus.value = SenderStatus.Idle
    }
}
