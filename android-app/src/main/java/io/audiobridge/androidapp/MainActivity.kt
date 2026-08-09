package io.audiobridge.androidapp

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.audiobridge.androidapp.service.AudioCaptureService
import io.audiobridge.androidapp.ui.SenderInput
import io.audiobridge.androidapp.ui.SenderNotice
import io.audiobridge.androidapp.ui.SenderScreen
import io.audiobridge.androidapp.ui.SenderStatusStore
import io.audiobridge.androidapp.ui.TransportConfigInput

class MainActivity : ComponentActivity() {
    private var pendingStart: TransportConfigInput? = null

    private val statusStore: SenderStatusStore
        get() = (application as AudioBridgeAndroidApplication).senderStatusStore

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                launchProjectionConsent()
            } else {
                pendingStart = null
                statusStore.publishNotice(SenderNotice.AUDIO_PERMISSION_DENIED)
            }
        }

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val start = pendingStart
            pendingStart = null
            val projectionData = result.data
            if (start == null) return@registerForActivityResult

            if (result.resultCode != Activity.RESULT_OK || projectionData == null) {
                statusStore.publishNotice(SenderNotice.PROJECTION_PERMISSION_DENIED)
                return@registerForActivityResult
            }

            try {
                startForegroundService(
                    AudioCaptureService.startIntent(
                        context = this,
                        config = start,
                        resultCode = result.resultCode,
                        projectionData = projectionData,
                    ),
                )
            } catch (_: RuntimeException) {
                statusStore.publishNotice(SenderNotice.SERVICE_START_FAILED)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val savedHost = savedInstanceState?.getString(STATE_PENDING_HOST)
        val savedPort = savedInstanceState?.getInt(STATE_PENDING_PORT, 0) ?: 0
        if (!savedHost.isNullOrBlank() && savedPort in 1..65_535) {
            pendingStart = TransportConfigInput(savedHost, savedPort)
            statusStore.beginConsent()
        }

        setContent {
            val status by statusStore.status.collectAsStateWithLifecycle()

            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    SenderScreen(
                        status = status,
                        onStart = ::requestStart,
                        onStop = ::requestStop,
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        pendingStart?.let { pending ->
            outState.putString(STATE_PENDING_HOST, pending.host)
            outState.putInt(STATE_PENDING_PORT, pending.port)
        }
        super.onSaveInstanceState(outState)
    }

    private fun requestStart(host: String, port: String) {
        val config = SenderInput.parse(host, port).getOrElse {
            statusStore.publishNotice(SenderNotice.INVALID_INPUT)
            return
        }
        pendingStart = config
        statusStore.beginConsent()

        val missingPermissions = buildList {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                add(Manifest.permission.RECORD_AUDIO)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (missingPermissions.isEmpty()) {
            launchProjectionConsent()
        } else {
            permissionLauncher.launch(missingPermissions.toTypedArray())
        }
    }

    private fun launchProjectionConsent() {
        if (pendingStart == null) return
        val manager = getSystemService(MediaProjectionManager::class.java)
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun requestStop() {
        try {
            startService(AudioCaptureService.stopIntent(this))
        } catch (_: RuntimeException) {
            statusStore.publishNotice(SenderNotice.SERVICE_START_FAILED)
        }
    }

    companion object {
        private const val STATE_PENDING_HOST = "pendingHost"
        private const val STATE_PENDING_PORT = "pendingPort"
    }
}
