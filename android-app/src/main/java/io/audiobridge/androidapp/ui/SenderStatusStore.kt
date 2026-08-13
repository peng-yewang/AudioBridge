package io.audiobridge.androidapp.ui

import io.audiobridge.androidapp.session.SenderSnapshot
import io.audiobridge.androidapp.session.SenderFailureCategory
import io.audiobridge.androidapp.session.SenderState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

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

enum class SenderNotice {
    INVALID_INPUT,
    AUDIO_PERMISSION_DENIED,
    PROJECTION_PERMISSION_DENIED,
    SERVICE_COMMAND_REJECTED,
    SERVICE_START_FAILED,
}

data class SenderStatus(
    val snapshot: SenderSnapshot = SenderSnapshot.idle(),
    val notice: SenderNotice? = null,
    val consentPending: Boolean = false,
)

class SenderStatusStore {
    private val mutableStatus = MutableStateFlow(SenderStatus())
    val status: StateFlow<SenderStatus> = mutableStatus.asStateFlow()

    fun publish(snapshot: SenderSnapshot) {
        mutableStatus.value = SenderStatus(snapshot = snapshot)
    }

    fun beginConsent() {
        mutableStatus.update { current ->
            SenderStatus(
                snapshot = current.snapshot.takeIf { it.isActiveSession() } ?: SenderSnapshot.idle(),
                notice = null,
                consentPending = true,
            )
        }
    }

    fun publishNotice(notice: SenderNotice) {
        mutableStatus.update { current ->
            SenderStatus(
                snapshot = current.snapshot.takeIf { it.isActiveSession() } ?: SenderSnapshot.idle(),
                notice = notice,
                consentPending = false,
            )
        }
    }

    fun publishFailure(
        category: SenderFailureCategory,
        message: String,
        cause: Throwable? = null,
    ) {
        val metrics = mutableStatus.value.snapshot.metrics
        publish(
            SenderSnapshot(
                state = SenderState.FAILED,
                message = message,
                failureCategory = category,
                metrics = metrics,
                failureCause = cause,
            ),
        )
    }

    private fun SenderSnapshot.isActiveSession(): Boolean =
        state in setOf(
            SenderState.STARTING,
            SenderState.CONNECTING,
            SenderState.NEGOTIATING,
            SenderState.STREAMING,
            SenderState.STOPPING,
        )
}
