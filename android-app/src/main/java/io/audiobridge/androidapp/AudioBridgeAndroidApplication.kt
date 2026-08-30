package io.audiobridge.androidapp

import android.app.Application
import io.audiobridge.androidapp.ui.SenderStatusStore

class AudioBridgeAndroidApplication : Application() {
    val senderStatusStore by lazy { SenderStatusStore() }
}
