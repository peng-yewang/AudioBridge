package io.audiobridge.desktop.network;

import io.audiobridge.desktop.audio.renderer.ControllableAudioRenderer;
import io.audiobridge.desktop.audio.renderer.DiscardingPcmOutput;
import io.audiobridge.desktop.audio.renderer.JitterSource;
import io.audiobridge.desktop.audio.renderer.RendererConfig;
import io.audiobridge.desktop.audio.renderer.SimulatedAudioRenderer;
import io.audiobridge.desktop.session.SessionManager;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AudioServerTest {

    @Test
    void stopWaitsForRendererTerminationBeforeReturning() throws Exception {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        CountDownLatch rendererCreated = new CountDownLatch(1);
        SessionManager sessions = new SessionManager((sessionId, pipeline, failureListener) -> {
            renderer.observe(pipeline);
            renderer.attachFailureListener(failureListener);
            rendererCreated.countDown();
            return renderer;
        });
        AudioServer server = new AudioServer(sessions, 0);
        ExecutorService stopper = Executors.newSingleThreadExecutor();

        server.start();
        try (Socket client = new Socket("127.0.0.1", server.localPort())) {
            assertTrue(rendererCreated.await(2, TimeUnit.SECONDS));

            Future<?> stopped = stopper.submit(server::stop);
            assertTrue(renderer.awaitStop(Duration.ofSeconds(2)));
            assertFalse(stopped.isDone());

            renderer.completeTermination();
            stopped.get(10, TimeUnit.SECONDS);

            assertFalse(server.isRunning());
            assertEquals(0, sessions.size());
        } finally {
            renderer.completeTermination();
            server.stop();
            stopper.shutdownNow();
        }
    }

    @Test
    void startsOnAnEphemeralPortAcceptsAClientAndStopsSynchronously() throws Exception {
        SessionManager sessions = simulatedSessions();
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
            AudioServer server = new AudioServer(simulatedSessions(), blocker.getLocalPort());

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

    private static SessionManager simulatedSessions() {
        return new SessionManager((sessionId, pipeline, failureListener) ->
                new SimulatedAudioRenderer(
                        sessionId,
                        pipeline,
                        RendererConfig.stableDefault(),
                        new DiscardingPcmOutput(),
                        JitterSource.none(),
                        failureListener
                )
        );
    }
}
