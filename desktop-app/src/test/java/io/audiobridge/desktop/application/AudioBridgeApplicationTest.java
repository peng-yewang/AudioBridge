package io.audiobridge.desktop.application;

import io.audiobridge.desktop.audio.renderer.AudioRendererFactory;
import io.audiobridge.desktop.audio.renderer.ControllableAudioRenderer;
import io.audiobridge.desktop.audio.wasapi.WasapiAudioRendererFactory;
import io.audiobridge.desktop.network.AudioServer;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AudioBridgeApplicationTest {

    @Test
    void productionContextSelectsWasapiWhileTestsCanInjectANonNativeFactory() throws Exception {
        ApplicationContext production = new ApplicationContext(0);
        AudioRendererFactory fake = (sessionId, pipeline, failureListener) ->
                new ControllableAudioRenderer();
        ApplicationContext injected = new ApplicationContext(0, fake);

        assertInstanceOf(
                WasapiAudioRendererFactory.class,
                configuredRendererFactory(production)
        );
        assertSame(fake, configuredRendererFactory(injected));

        production.initialize();
        production.shutdown();
    }

    @Test
    void injectableContextRejectsANullRendererFactory() {
        NullPointerException failure = assertThrows(
                NullPointerException.class,
                () -> new ApplicationContext(0, null)
        );

        assertTrue(failure.getMessage().contains("renderer factory"));
    }

    @Test
    void applicationShutdownIsTheBoundaryThatWaitsForRendererTermination() throws Exception {
        int port = availablePort();
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        CountDownLatch rendererCreated = new CountDownLatch(1);
        AudioRendererFactory fake = (sessionId, pipeline, failureListener) -> {
            renderer.observe(pipeline);
            renderer.attachFailureListener(failureListener);
            rendererCreated.countDown();
            return renderer;
        };
        ApplicationContext context = new ApplicationContext(port, fake);
        ExecutorService shutdownCaller = Executors.newSingleThreadExecutor();

        context.initialize();
        context.start();
        try (Socket ignored = new Socket("127.0.0.1", port)) {
            assertTrue(rendererCreated.await(2, TimeUnit.SECONDS));

            Future<?> shutdown = shutdownCaller.submit(context::shutdown);
            assertTrue(renderer.awaitStop(Duration.ofSeconds(2)));
            assertFalse(shutdown.isDone());

            renderer.completeTermination();
            shutdown.get(10, TimeUnit.SECONDS);
        } finally {
            renderer.completeTermination();
            context.shutdown();
            shutdownCaller.shutdownNow();
        }
    }

    @Test
    void usesTheDefaultPortWhenNoArgumentIsProvided() {
        assertEquals(AudioServer.DEFAULT_PORT, AudioBridgeApplication.resolvePort(new String[0]));
    }

    @Test
    void acceptsAConfiguredTcpPortAsTheOnlyArgument() {
        assertEquals(30123, AudioBridgeApplication.resolvePort(new String[]{"30123"}));
    }

    @Test
    void rejectsInvalidPortArgumentsBeforeStartingNetty() {
        assertThrows(
                IllegalArgumentException.class,
                () -> AudioBridgeApplication.resolvePort(new String[]{"70000"})
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> AudioBridgeApplication.resolvePort(new String[]{"not-a-port"})
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> AudioBridgeApplication.resolvePort(new String[]{"28766", "extra"})
        );
    }

    private static AudioRendererFactory configuredRendererFactory(
            ApplicationContext context
    ) throws ReflectiveOperationException {
        Field field = ApplicationContext.class.getDeclaredField("rendererFactory");
        field.setAccessible(true);
        return (AudioRendererFactory) field.get(context);
    }

    private static int availablePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
