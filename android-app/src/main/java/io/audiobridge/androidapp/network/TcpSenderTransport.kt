package io.audiobridge.androidapp.network

import io.audiobridge.protocol.Packet
import io.audiobridge.protocol.PacketHeader
import io.audiobridge.protocol.codec.PacketCodec
import io.audiobridge.protocol.codec.ProtocolCodecException
import io.audiobridge.protocol.message.AudioPacket
import io.audiobridge.protocol.message.HandshakePacket
import io.audiobridge.protocol.message.HandshakeResponsePacket
import io.audiobridge.protocol.message.HandshakeResponseStatus
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer

class TcpSenderTransport(
    private val config: TransportConfig,
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
) : SenderTransport {
    private val codec = PacketCodec()
    private val inboundBytes = ByteArray(PacketHeader.MAX_FRAME_LENGTH)
    private val inboundBuffer = ByteBuffer.wrap(inboundBytes)
    private val outboundBytes = ByteArray(AUDIO_WIRE_BYTES)
    private val outboundBuffer = ByteBuffer.wrap(outboundBytes)
    private val lifecycleLock = Any()

    @Volatile
    private var state = State.NEW

    private var socket: Socket? = null
    private var nextSequence = HANDSHAKE_SEQUENCE

    override fun connectAndNegotiate() {
        val candidate = Socket()
        publishForConnect(candidate)

        try {
            candidate.connect(
                InetSocketAddress(config.host, config.port),
                config.connectTimeoutMillis,
            )
            candidate.tcpNoDelay = true
            candidate.soTimeout = config.handshakeTimeoutMillis
            transitionToNegotiating()

            writePacket(
                HandshakePacket(
                    HANDSHAKE_SEQUENCE,
                    clock.nowMicros(),
                    SAMPLE_RATE,
                    CHANNELS,
                    BIT_DEPTH,
                ),
                candidate.getOutputStream(),
            )
            nextSequence = HANDSHAKE_SEQUENCE + 1

            val response = readHandshakeResponse(candidate.getInputStream())
            validateResponse(response)
            candidate.soTimeout = 0
            transitionToAccepted()
        } catch (failure: TransportException) {
            failAndClose(candidate)
            throw failure
        } catch (failure: ProtocolCodecException) {
            failAndClose(candidate)
            throw TransportException(
                TransportException.Kind.PROTOCOL,
                "Invalid handshake response: ${failure.message}",
                failure,
            )
        } catch (failure: IOException) {
            val translated = ioFailure("TCP negotiation failed", failure)
            failAndClose(candidate)
            throw translated
        }
    }

    override fun sendPcm(pcmBytes: ByteArray, length: Int) {
        val activeSocket = acceptedSocket()
        if (length != PCM_FRAME_BYTES || pcmBytes.size != PCM_FRAME_BYTES) {
            throw TransportException(
                TransportException.Kind.STATE,
                "PCM frame must be exactly $PCM_FRAME_BYTES bytes",
            )
        }

        try {
            writePacket(
                AudioPacket(
                    nextSequence,
                    clock.nowMicros(),
                    SAMPLE_RATE,
                    CHANNELS,
                    FRAME_DURATION_MILLIS,
                    pcmBytes,
                ),
                activeSocket.getOutputStream(),
            )
            nextSequence += 1
        } catch (failure: ProtocolCodecException) {
            failAndClose(activeSocket)
            throw TransportException(
                TransportException.Kind.PROTOCOL,
                "Could not encode AUDIO frame: ${failure.message}",
                failure,
            )
        } catch (failure: IOException) {
            val translated = ioFailure("Could not send AUDIO frame", failure)
            failAndClose(activeSocket)
            throw translated
        }
    }

    override fun close() {
        val socketToClose = synchronized(lifecycleLock) {
            if (state == State.CLOSED) {
                return
            }
            state = State.CLOSED
            socket.also { socket = null }
        }
        try {
            socketToClose?.close()
        } catch (_: IOException) {
            // The transport is closed even if the platform reports a close failure.
        }
    }

    private fun publishForConnect(candidate: Socket) {
        val published = synchronized(lifecycleLock) {
            if (state != State.NEW) {
                false
            } else {
                state = State.CONNECTING
                socket = candidate
                true
            }
        }
        if (!published) {
            candidate.close()
            throw stateFailure("Transport can only negotiate once")
        }
    }

    private fun transitionToNegotiating() {
        synchronized(lifecycleLock) {
            if (state == State.CLOSED) {
                throw stateFailure("Transport was closed during connection")
            }
            if (state != State.CONNECTING) {
                throw stateFailure("Transport is not connecting")
            }
            state = State.NEGOTIATING
        }
    }

    private fun transitionToAccepted() {
        synchronized(lifecycleLock) {
            if (state == State.CLOSED) {
                throw stateFailure("Transport was closed during negotiation")
            }
            if (state != State.NEGOTIATING) {
                throw stateFailure("Transport is not negotiating")
            }
            state = State.ACCEPTED
        }
    }

    private fun acceptedSocket(): Socket =
        synchronized(lifecycleLock) {
            if (state != State.ACCEPTED) {
                throw stateFailure(
                    if (state == State.CLOSED) "Transport is closed" else "Transport is not accepted",
                )
            }
            socket ?: throw stateFailure("Accepted transport has no socket")
        }

    private fun writePacket(packet: Packet, output: OutputStream) {
        outboundBuffer.clear()
        codec.encode(packet, outboundBuffer)
        output.write(outboundBytes, 0, outboundBuffer.position())
        output.flush()
    }

    private fun readHandshakeResponse(input: InputStream): HandshakeResponsePacket {
        inboundBuffer.clear()
        while (true) {
            inboundBuffer.flip()
            val packet = codec.decodeNext(inboundBuffer)
            if (packet != null) {
                return packet as? HandshakeResponsePacket
                    ?: throw TransportException(
                        TransportException.Kind.PROTOCOL,
                        "Expected HANDSHAKE_RESPONSE but received ${packet.header().type()}",
                    )
            }
            inboundBuffer.compact()
            if (!inboundBuffer.hasRemaining()) {
                throw TransportException(
                    TransportException.Kind.PROTOCOL,
                    "Handshake response exceeds maximum frame length",
                )
            }

            val offset = inboundBuffer.position()
            val count = input.read(inboundBytes, offset, inboundBuffer.remaining())
            if (count < 0) {
                throw IOException("Connection closed before a complete handshake response")
            }
            inboundBuffer.position(offset + count)
        }
    }

    private fun validateResponse(response: HandshakeResponsePacket) {
        if (response.requestSequence() != HANDSHAKE_SEQUENCE) {
            throw TransportException(
                TransportException.Kind.PROTOCOL,
                "Handshake response requestSequence ${response.requestSequence()} does not match $HANDSHAKE_SEQUENCE",
            )
        }
        if (response.serverSampleRate() != SAMPLE_RATE ||
            response.serverChannels() != CHANNELS ||
            response.serverBitDepth() != BIT_DEPTH
        ) {
            throw TransportException(
                TransportException.Kind.PROTOCOL,
                "Handshake response audio format must be 48000 Hz, 2 channels, 16-bit",
            )
        }
        if (response.status() != HandshakeResponseStatus.ACCEPTED) {
            throw TransportException(
                kind = TransportException.Kind.NEGOTIATION_REJECTED,
                message = "Handshake rejected with status ${response.status()}",
                rejectionStatus = response.status(),
            )
        }
    }

    private fun ioFailure(message: String, cause: IOException): TransportException =
        if (state == State.CLOSED) {
            stateFailure("Transport is closed", cause)
        } else {
            TransportException(TransportException.Kind.NETWORK, message, cause)
        }

    private fun failAndClose(failedSocket: Socket) {
        synchronized(lifecycleLock) {
            if (state != State.CLOSED) {
                state = State.FAILED
            }
            if (socket === failedSocket) {
                socket = null
            }
        }
        try {
            failedSocket.close()
        } catch (_: IOException) {
            // Preserve the original transport failure.
        }
    }

    private fun stateFailure(message: String, cause: Throwable? = null) =
        TransportException(TransportException.Kind.STATE, message, cause)

    private enum class State {
        NEW,
        CONNECTING,
        NEGOTIATING,
        ACCEPTED,
        FAILED,
        CLOSED,
    }

    companion object {
        private const val SAMPLE_RATE = 48_000
        private const val CHANNELS: Byte = 2
        private const val BIT_DEPTH: Byte = 16
        private const val FRAME_DURATION_MILLIS: Short = 20
        private const val PCM_FRAME_BYTES = 3_840
        private const val AUDIO_METADATA_BYTES = 11
        private const val AUDIO_WIRE_BYTES = PacketHeader.HEADER_SIZE + AUDIO_METADATA_BYTES + PCM_FRAME_BYTES
        private const val HANDSHAKE_SEQUENCE = 1L
    }
}
