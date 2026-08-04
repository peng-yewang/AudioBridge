package io.audiobridge.androidapp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.audiobridge.androidapp.ui.SenderScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val statusStore =
            (application as AudioBridgeAndroidApplication).senderStatusStore

        setContent {
            val status by statusStore.status.collectAsStateWithLifecycle()

            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    SenderScreen(
                        status = status,
                        onStart = statusStore::start,
                        onStop = statusStore::stop,
                    )
                }
            }
        }
    }
}
