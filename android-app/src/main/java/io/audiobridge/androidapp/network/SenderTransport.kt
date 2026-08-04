package io.audiobridge.androidapp.network

import java.io.Closeable

interface SenderTransport : Closeable {
    @Throws(TransportException::class)
    fun connectAndNegotiate()

    @Throws(TransportException::class)
    fun sendPcm(pcmBytes: ByteArray, length: Int)

    override fun close()
}
