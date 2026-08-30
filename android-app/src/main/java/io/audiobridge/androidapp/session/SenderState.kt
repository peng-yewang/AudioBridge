package io.audiobridge.androidapp.session

enum class SenderState {
    IDLE,
    STARTING,
    CONNECTING,
    NEGOTIATING,
    STREAMING,
    STOPPING,
    STOPPED,
    FAILED,
}
