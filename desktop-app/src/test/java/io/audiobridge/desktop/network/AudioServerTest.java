package io.audiobridge.desktop.network;

import io.audiobridge.desktop.session.SessionManager;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AudioServerTest {

    @Test
    void startsOnAnEphemeralPortAcceptsAClientAndStopsSynchronously() throws Exception {
        SessionManager sessions = new SessionManager();
        AudioServer server = new AudioServer(sessions, 0);

        server.start();
        int port = server.localPort();

        try (Socket client = new Socket()) {
            assertTrue(server.isRunning());
            assertTrue(port > 0);

            client.connect(new InetSocketAddress("127.0.0.1", port), 2_000);
            await(Duration.ofSeconds(2), () -> sessions.size() == 1);

            client.setSoTimeout(2_000);
            server.stop();

            assertFalse(server.isRunning());
            assertEquals(0, sessions.size());
            assertEquals(-1, client.getInputStream().read());
        } finally {
            server.stop();
        }
    }

    @Test
    void rollsBackLifecycleWhenPortBindingFails() throws IOException {
        try (ServerSocket blocker = new ServerSocket(0)) {
            AudioServer server = new AudioServer(new SessionManager(), blocker.getLocalPort());

            assertThrows(IllegalStateException.class, server::start);
            assertFalse(server.isRunning());

            server.stop();
        }
    }

    private static void await(Duration timeout, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while(!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(condition.getAsBoolean(), "Condition was not met before timeout");
    }
}
