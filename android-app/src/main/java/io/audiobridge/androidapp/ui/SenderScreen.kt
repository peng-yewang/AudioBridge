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

@Composable
fun SenderScreen(
    status: SenderStatus,
    onStart: (host: String, port: String) -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val defaultPort = stringResource(R.string.default_port)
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
            Button(onClick = { onStart(host, port) }) {
                Text(stringResource(R.string.start_button))
            }
            Button(onClick = onStop) {
                Text(stringResource(R.string.stop_button))
            }
        }
        Text(
            text = stringResource(
                when (status) {
                    SenderStatus.Idle -> R.string.status_idle
                    SenderStatus.InvalidInput -> R.string.status_invalid_input
                    SenderStatus.CaptureNotActive -> R.string.status_capture_not_active
                },
            ),
        )
    }
}
