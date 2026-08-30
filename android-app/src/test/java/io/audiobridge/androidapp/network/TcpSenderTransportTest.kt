package io.audiobridge.androidapp.network

import io.audiobridge.protocol.Packet
import io.audiobridge.protocol.PacketHeader
import io.audiobridge.protocol.PacketType
import io.audiobridge.protocol.codec.PacketCodec
import io.audiobridge.protocol.message.AudioPacket
import io.audiobridge.protocol.message.HandshakePacket
import io.audiobridge.protocol.message.HandshakeResponsePacket
import io.audiobridge.protocol.message.HandshakeResponseStatus
import io.audiobridge.protocol.message.HeartbeatPacket
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class TcpSenderTransportTest {
    @Test
    fun packetReaderRetainsSecondPacketWhenOneReadContainsTwoFrames() {
        val firstPcm = ByteArray(PCM_BYTES) { 0x11 }
        val secondPcm = ByteArray(PCM_BYTES) { 0x22 }
        val first = AudioPacket(2L, 20L, SAMPLE_RATE, CHANNELS, FRAME_DURATION_MILLIS, firstPcm)
        val second = AudioPacket(3L, 30L, SAMPLE_RATE, CHANNELS, FRAME_DURATION_MILLIS, secondPcm)
        val input = PacketReader(ByteArrayInputStream(encoded(first) + encoded(second)))

        assertAudio(readPacket(input) as AudioPacket, 2L, 20L, firstPcm)
        assertAudio(readPacket(input) as AudioPacket, 3L, 30L, secondPcm)
    }

    @Test(timeout = 5_000)
    fun waitsForFragmentedCorrelatedAcceptanceBeforeSendingExactAudioFrames() {
        val timestamps = longArrayOf(101L, 202L, 303L)
        val firstPcm = ByteArray(PCM_BYTES) { index -> index.toByte() }
        val secondPcm = ByteArray(PCM_BYTES) { index -> (255 - index).toByte() }

        loopbackServer { input, output ->
            val handshake = readPacket(input) as HandshakePacket
            assertEquals(1L, handshake.header().sequence())
            assertEquals(timestamps[0], handshake.header().timestamp())
            assertEquals(SAMPLE_RATE, handshake.sampleRate())
            assertEquals(CHANNELS, handshake.channels())
            assertEquals(BIT_DEPTH, handshake.bitDepth())

            writeFragmented(output, encoded(acceptedResponse(handshake.header().sequence())))

            val firstAudio = readPacket(input) as AudioPacket
            val secondAudio = readPacket(input) as AudioPacket
            assertAudio(firstAudio, 2L, timestamps[1], firstPcm)
            assertAudio(secondAudio, 3L, timestamps[2], secondPcm)
        }.use { endpoint ->
            TcpSenderTransport(endpoint.config, fixedClock(*timestamps)).use { transport ->
                transport.connectAndNegotiate()
                transport.sendPcm(firstPcm, firstPcm.size)
                transport.sendPcm(secondPcm, secondPcm.size)
            }
        }
    }

    @Test(timeout = 8_000)
    fun exposesEachServerRejectionWithoutAcceptingTheSession() {
        val rejectedStatuses = listOf(
            HandshakeResponseStatus.UNSUPPORTED_AUDIO_FORMAT,
            HandshakeResponseStatus.INVALID_STATE,
            HandshakeResponseStatus.SERVER_ERROR,
        )

        rejectedStatuses.forEach { status ->
            loopbackServer { input, output ->
                val handshake = readPacket(input) as HandshakePacket
                output.write(encoded(response(handshake.header().sequence(), status)))
                output.flush()
            }.use { endpoint ->
                TcpSenderTransport(endpoint.config, fixedClock(10L)).use { transport ->
                    val failure = assertThrows(TransportException::class.java) {
                        transport.connectAndNegotiate()
                    }
                    assertEquals(TransportException.Kind.NEGOTIATION_REJECTED, failure.kind)
                    assertEquals(status, failure.rejectionStatus)

                    val stateFailure = assertThrows(TransportException::class.java) {
                        transport.sendPcm(ByteArray(PCM_BYTES), PCM_BYTES)
                    }
                    assertEquals(TransportException.Kind.STATE, stateFailure.kind)
                }
            }
        }
    }

    @Test(timeout = 5_000)
    fun rejectsHandshakeResponseForAnotherRequest() {
        loopbackServer { input, output ->
            readPacket(input) as HandshakePacket
            output.write(encoded(acceptedResponse(requestSequence = 2L)))
            output.flush()
        }.use { endpoint ->
            val failure = assertThrows(TransportException::class.java) {
                TcpSenderTransport(endpoint.config, fixedClock(10L)).use { transport ->
                    transport.connectAndNegotiate()
                }
            }

            assertEquals(TransportException.Kind.PROTOCOL, failure.kind)
        }
    }

    @Test(timeout = 5_000)
    fun surfacesNoncanonicalResponseBytesAsProtocolFailure() {
        expectProtocolFailure(rawResponse(sampleRate = 44_100))
        expectProtocolFailure(rawResponse(channels = 1))
        expectProtocolFailure(rawResponse(bitDepth = 24))
    }

    @Test(timeout = 5_000)
    fun rejectsWrongHandshakeResponseType() {
        expectProtocolFailure(encoded(HeartbeatPacket(2L, 20L)))
    }

    @Test(timeout = 5_000)
    fun rejectsMalformedHandshakeResponseMagic() {
        val bytes = encoded(acceptedResponse())
        bytes[0] = 0

        expectProtocolFailure(bytes, fragmented = false)
    }

    @Test(timeout = 5_000)
    fun reportsEofBeforeHandshakeResponseAsNetworkFailure() {
        loopbackServer { input, _ ->
            readPacket(input) as HandshakePacket
        }.use { endpoint ->
            val failure = assertThrows(TransportException::class.java) {
                TcpSenderTransport(endpoint.config, fixedClock(10L)).use { transport ->
                    transport.connectAndNegotiate()
                }
            }

            assertEquals(TransportException.Kind.NETWORK, failure.kind)
        }
    }

    @Test(timeout = 5_000)
    fun reportsHandshakeTimeoutAndDoesNotLeaveTheServerThreadRunning() {
        val releaseServer = CountDownLatch(1)
        loopbackServer(
            handshakeTimeoutMillis = 100,
        ) { input, _ ->
            readPacket(input) as HandshakePacket
            assertTrue(releaseServer.await(2, TimeUnit.SECONDS))
        }.use { endpoint ->
            try {
                val failure = assertThrows(TransportException::class.java) {
                    TcpSenderTransport(endpoint.config, fixedClock(10L)).use { transport ->
                        transport.connectAndNegotiate()
                    }
                }
                assertEquals(TransportException.Kind.NETWORK, failure.kind)
            } finally {
                releaseServer.countDown()
            }
        }
    }

    @Test(timeout = 5_000)
    fun closeUnblocksPendingHandshakeReadAndIsIdempotent() {
        val handshakeRead = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        loopbackServer { input, _ ->
            readPacket(input) as HandshakePacket
            handshakeRead.countDown()
            assertTrue(releaseServer.await(2, TimeUnit.SECONDS))
        }.use { endpoint ->
            val transport = TcpSenderTransport(
                endpoint.config.copy(handshakeTimeoutMillis = 2_000),
                fixedClock(10L),
            )
            val worker = namedSingleThreadExecutor("transport-close-test")
            try {
                val outcome = worker.submit(Callable {
                    try {
                        transport.connectAndNegotiate()
                        null
                    } catch (failure: Throwable) {
                        failure
                    }
                })
                assertTrue(handshakeRead.await(1, TimeUnit.SECONDS))

                transport.close()
                transport.close()

                val failure = outcome.get(1, TimeUnit.SECONDS)
                assertTrue(failure is TransportException)
                assertEquals(TransportException.Kind.STATE, (failure as TransportException).kind)
            } finally {
                transport.close()
                releaseServer.countDown()
                shutdown(worker)
            }
        }
    }

    @Test(timeout = 5_000)
    fun enforcesAcceptedStateAndExactPcmFrameSize() {
        val transport = TcpSenderTransport(
            TransportConfig("127.0.0.1", 65_535),
            fixedClock(10L),
        )
        val beforeConnect = assertThrows(TransportException::class.java) {
            transport.sendPcm(ByteArray(PCM_BYTES), PCM_BYTES)
        }
        assertEquals(TransportException.Kind.STATE, beforeConnect.kind)
        transport.close()
        val afterClose = assertThrows(TransportException::class.java) {
            transport.sendPcm(ByteArray(PCM_BYTES), PCM_BYTES)
        }
        assertEquals(TransportException.Kind.STATE, afterClose.kind)

        loopbackServer { input, output ->
            val handshake = readPacket(input) as HandshakePacket
            output.write(encoded(acceptedResponse(handshake.header().sequence())))
            output.flush()
        }.use { endpoint ->
            TcpSenderTransport(endpoint.config, fixedClock(20L)).use { accepted ->
                accepted.connectAndNegotiate()

                assertEquals(
                    TransportException.Kind.STATE,
                    assertThrows(TransportException::class.java) {
                        accepted.sendPcm(ByteArray(PCM_BYTES), PCM_BYTES - 1)
                    }.kind,
                )
                assertEquals(
                    TransportException.Kind.STATE,
                    assertThrows(TransportException::class.java) {
                        accepted.sendPcm(ByteArray(PCM_BYTES + 1), PCM_BYTES)
                    }.kind,
                )
            }
        }
    }

    @Test
    fun transportConfigValidatesNetworkCoordinatesAndBoundedTimeouts() {
        val defaults = TransportConfig("receiver.local", 42_000)
        assertEquals(3_000, defaults.connectTimeoutMillis)
        assertEquals(3_000, defaults.handshakeTimeoutMillis)

        assertThrows(IllegalArgumentException::class.java) { TransportConfig(" ", 42_000) }
        assertThrows(IllegalArgumentException::class.java) { TransportConfig("host", 0) }
        assertThrows(IllegalArgumentException::class.java) { TransportConfig("host", 65_536) }
        assertThrows(IllegalArgumentException::class.java) {
            TransportConfig("host", 42_000, connectTimeoutMillis = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TransportConfig("host", 42_000, handshakeTimeoutMillis = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TransportConfig(
                "host",
                42_000,
                connectTimeoutMillis = TransportConfig.MAX_TIMEOUT_MILLIS + 1,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            TransportConfig(
                "host",
                42_000,
                handshakeTimeoutMillis = TransportConfig.MAX_TIMEOUT_MILLIS + 1,
            )
        }
    }

    private fun expectProtocolFailure(
        responseBytes: ByteArray,
        fragmented: Boolean = true,
    ) {
        loopbackServer { input, output ->
            readPacket(input) as HandshakePacket
            if (fragmented) {
                writeFragmented(output, responseBytes)
            } else {
                output.write(responseBytes)
                output.flush()
            }
        }.use { endpoint ->
            val failure = assertThrows(TransportException::class.java) {
                TcpSenderTransport(endpoint.config, fixedClock(10L)).use { transport ->
                    transport.connectAndNegotiate()
                }
            }
            assertEquals(TransportException.Kind.PROTOCOL, failure.kind)
        }
    }

    private class LoopbackEndpoint(
        val config: TransportConfig,
        private val serverSocket: ServerSocket,
        private val executor: ExecutorService,
        private val completion: Future<Unit>,
    ) : Closeable {
        override fun close() {
            serverSocket.close()
            executor.shutdown()
            try {
                completion.get(2, TimeUnit.SECONDS)
            } catch (failure: ExecutionException) {
                throw AssertionError("Loopback server failed", failure.cause)
            } finally {
                if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                    executor.shutdownNow()
                    assertTrue(
                        "Loopback executor did not terminate",
                        executor.awaitTermination(2, TimeUnit.SECONDS),
                    )
                }
            }
        }
    }

    companion object {
        private const val SAMPLE_RATE = 48_000
        private const val CHANNELS: Byte = 2
        private const val BIT_DEPTH: Byte = 16
        private const val FRAME_DURATION_MILLIS: Short = 20
        private const val PCM_BYTES = 3_840
        private val codec = PacketCodec()

        private fun loopbackServer(
            handshakeTimeoutMillis: Int = 500,
            handler: (PacketReader, OutputStream) -> Unit,
        ): LoopbackEndpoint {
            val address = InetAddress.getLoopbackAddress()
            val serverSocket = ServerSocket(0, 1, address).apply {
                soTimeout = 2_000
            }
            val executor = namedSingleThreadExecutor("transport-loopback-${serverSocket.localPort}")
            val completion = executor.submit(Callable {
                serverSocket.accept().use { socket ->
                    socket.soTimeout = 2_000
                    handler(PacketReader(socket.getInputStream()), socket.getOutputStream())
                }
            })
            return LoopbackEndpoint(
                config = TransportConfig(
                    host = requireNotNull(address.hostAddress),
                    port = serverSocket.localPort,
                    connectTimeoutMillis = 1_000,
                    handshakeTimeoutMillis = handshakeTimeoutMillis,
                ),
                serverSocket = serverSocket,
                executor = executor,
                completion = completion,
            )
        }

        private fun readPacket(input: PacketReader): Packet = input.readPacket()

        private class PacketReader(private val input: InputStream) {
            private val decoder = PacketCodec()
            private val inbound = ByteBuffer.allocate(PacketHeader.MAX_FRAME_LENGTH)

            fun readPacket(): Packet {
                while (true) {
                    inbound.flip()
                    val packet = decoder.decodeNext(inbound)
                    inbound.compact()
                    if (packet != null) return packet
                    if (!inbound.hasRemaining()) {
                        throw AssertionError("Packet exceeded fixed maximum frame storage")
                    }
                    val offset = inbound.position()
                    val count = input.read(inbound.array(), offset, inbound.remaining())
                    if (count < 0) {
                        throw EOFException("Socket closed before a complete packet was read")
                    }
                    inbound.position(offset + count)
                }
            }
        }

        private fun encoded(packet: Packet): ByteArray {
            val buffer = ByteBuffer.allocate(codec.encodedLength(packet))
            codec.encode(packet, buffer)
            return buffer.array()
        }

        private fun acceptedResponse(requestSequence: Long = 1L): HandshakeResponsePacket =
            response(requestSequence, HandshakeResponseStatus.ACCEPTED)

        private fun response(
            requestSequence: Long,
            status: HandshakeResponseStatus,
        ): HandshakeResponsePacket =
            HandshakeResponsePacket(
                77L,
                88L,
                requestSequence,
                status,
                SAMPLE_RATE,
                CHANNELS,
                BIT_DEPTH,
            )

        private fun rawResponse(
            sampleRate: Int = SAMPLE_RATE,
            channels: Byte = CHANNELS,
            bitDepth: Byte = BIT_DEPTH,
        ): ByteArray =
            ByteBuffer.allocate(PacketHeader.HEADER_SIZE + 15)
                .putShort(PacketHeader.MAGIC)
                .put(PacketHeader.VERSION)
                .put(PacketType.HANDSHAKE_RESPONSE.value())
                .putLong(77L)
                .putLong(88L)
                .putInt(15)
                .putLong(1L)
                .put(HandshakeResponseStatus.ACCEPTED.value())
                .putInt(sampleRate)
                .put(channels)
                .put(bitDepth)
                .array()

        private fun writeFragmented(output: OutputStream, bytes: ByteArray) {
            val fragmentSizes = intArrayOf(1, 2, 3, 5, 8)
            var offset = 0
            var fragment = 0
            while (offset < bytes.size) {
                val count = minOf(fragmentSizes[fragment % fragmentSizes.size], bytes.size - offset)
                output.write(bytes, offset, count)
                output.flush()
                offset += count
                fragment += 1
            }
        }

        private fun assertAudio(
            packet: AudioPacket,
            sequence: Long,
            timestamp: Long,
            expectedPcm: ByteArray,
        ) {
            assertEquals(sequence, packet.header().sequence())
            assertEquals(timestamp, packet.header().timestamp())
            assertEquals(SAMPLE_RATE, packet.sampleRate())
            assertEquals(CHANNELS, packet.channels())
            assertEquals(FRAME_DURATION_MILLIS, packet.frameDuration())
            assertEquals(PCM_BYTES, packet.pcmData().size)
            assertArrayEquals(expectedPcm, packet.pcmData())
        }

        private fun fixedClock(vararg timestamps: Long): MonotonicClock {
            val index = AtomicInteger()
            return MonotonicClock {
                val position = index.getAndIncrement()
                check(position < timestamps.size) { "Clock was read more often than expected" }
                timestamps[position]
            }
        }

        private fun namedSingleThreadExecutor(name: String): ExecutorService =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, name).apply { isDaemon = false }
            }

        private fun shutdown(executor: ExecutorService) {
            executor.shutdownNow()
            assertTrue("Test executor did not terminate", executor.awaitTermination(2, TimeUnit.SECONDS))
        }
    }
}
