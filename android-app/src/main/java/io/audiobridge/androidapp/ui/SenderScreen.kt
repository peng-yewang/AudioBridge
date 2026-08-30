package io.audiobridge.androidapp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.audiobridge.androidapp.R
import io.audiobridge.androidapp.session.SenderFailureCategory
import io.audiobridge.androidapp.session.SenderState

enum class SenderMessage {
    READY,
    INVALID_INPUT,
    AUDIO_PERMISSION_DENIED,
    PROJECTION_PERMISSION_DENIED,
    SERVICE_COMMAND_REJECTED,
    SERVICE_START_FAILED,
    REQUESTING_CAPTURE_PERMISSION,
    STARTING,
    CONNECTING,
    NEGOTIATING,
    STREAMING,
    STOPPING,
    STOPPED,
    FAILED,
}

data class SenderScreenState(
    val startEnabled: Boolean,
    val stopEnabled: Boolean,
    val state: SenderState,
    val message: SenderMessage,
    val failureCategory: SenderFailureCategory?,
    val failureText: String?,
    val sentFrames: Long,
    val droppedFrames: Long,
    val queueWatermark: Int,
)

fun senderScreenState(status: SenderStatus): SenderScreenState {
    val snapshot = status.snapshot
    val active = snapshot.state in setOf(
        SenderState.STARTING,
        SenderState.CONNECTING,
        SenderState.NEGOTIATING,
        SenderState.STREAMING,
        SenderState.STOPPING,
    )
    val message = when {
        status.consentPending -> SenderMessage.REQUESTING_CAPTURE_PERMISSION
        status.notice != null -> when (status.notice) {
            SenderNotice.INVALID_INPUT -> SenderMessage.INVALID_INPUT
            SenderNotice.AUDIO_PERMISSION_DENIED -> SenderMessage.AUDIO_PERMISSION_DENIED
            SenderNotice.PROJECTION_PERMISSION_DENIED -> SenderMessage.PROJECTION_PERMISSION_DENIED
            SenderNotice.SERVICE_COMMAND_REJECTED -> SenderMessage.SERVICE_COMMAND_REJECTED
            SenderNotice.SERVICE_START_FAILED -> SenderMessage.SERVICE_START_FAILED
        }
        else -> when (snapshot.state) {
            SenderState.IDLE -> SenderMessage.READY
            SenderState.STARTING -> SenderMessage.STARTING
            SenderState.CONNECTING -> SenderMessage.CONNECTING
            SenderState.NEGOTIATING -> SenderMessage.NEGOTIATING
            SenderState.STREAMING -> SenderMessage.STREAMING
            SenderState.STOPPING -> SenderMessage.STOPPING
            SenderState.STOPPED -> SenderMessage.STOPPED
            SenderState.FAILED -> SenderMessage.FAILED
        }
    }
    return SenderScreenState(
        startEnabled = !active && !status.consentPending,
        stopEnabled = active,
        state = snapshot.state,
        message = message,
        failureCategory = snapshot.failureCategory,
        failureText = snapshot.message.takeIf { snapshot.state == SenderState.FAILED },
        sentFrames = snapshot.metrics.sentFrames,
        droppedFrames = snapshot.metrics.droppedFrames,
        queueWatermark = snapshot.metrics.queueWatermark,
    )
}

@Composable
fun SenderScreen(
    status: SenderStatus,
    onStart: (host: String, port: String) -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val defaultPort = stringResource(R.string.default_port)
    val screenState = senderScreenState(status)
    var host by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf(defaultPort) }

    Column(
        modifier = modifier.padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.sender_title),
            style = androidx.compose.material3.MaterialTheme.typography.headlineMedium,
        )
        OutlinedTextField(
            value = host,
            onValueChange = { host = it },
            label = { Text(stringResource(R.string.host_label)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
        OutlinedTextField(
            value = port,
            onValueChange = { port = it },
            label = { Text(stringResource(R.string.port_label)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = { onStart(host, port) },
                enabled = screenState.startEnabled,
            ) {
                Text(stringResource(R.string.start_button))
            }
            Button(
                onClick = onStop,
                enabled = screenState.stopEnabled,
            ) {
                Text(stringResource(R.string.stop_button))
            }
        }
        Text(text = stringResource(R.string.state_format, screenState.state.name))
        Text(
            text = stringResource(
                when (screenState.message) {
                    SenderMessage.READY -> R.string.status_idle
                    SenderMessage.INVALID_INPUT -> R.string.status_invalid_input
                    SenderMessage.AUDIO_PERMISSION_DENIED -> R.string.status_audio_permission_denied
                    SenderMessage.PROJECTION_PERMISSION_DENIED -> R.string.status_projection_permission_denied
                    SenderMessage.SERVICE_COMMAND_REJECTED -> R.string.status_service_command_rejected
                    SenderMessage.SERVICE_START_FAILED -> R.string.status_service_start_failed
                    SenderMessage.REQUESTING_CAPTURE_PERMISSION -> R.string.status_requesting_capture_permission
                    SenderMessage.STARTING -> R.string.status_starting
                    SenderMessage.CONNECTING -> R.string.status_connecting
                    SenderMessage.NEGOTIATING -> R.string.status_negotiating
                    SenderMessage.STREAMING -> R.string.status_streaming
                    SenderMessage.STOPPING -> R.string.status_stopping
                    SenderMessage.STOPPED -> R.string.status_stopped
                    SenderMessage.FAILED -> R.string.status_failed
                },
            ),
        )
        screenState.failureCategory?.let { category ->
            Text(text = stringResource(R.string.failure_category_format, category.name))
        }
        screenState.failureText?.let { failure -> Text(text = failure) }
        Text(text = stringResource(R.string.sent_frames_format, screenState.sentFrames))
        Text(text = stringResource(R.string.dropped_frames_format, screenState.droppedFrames))
        Text(text = stringResource(R.string.queue_watermark_format, screenState.queueWatermark))
    }
}
