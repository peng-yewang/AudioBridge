package io.audiobridge.androidapp.capture

class CaptureException(
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)
