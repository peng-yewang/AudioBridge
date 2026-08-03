package io.audiobridge.desktop.audio.wasapi;

import io.audiobridge.desktop.audio.renderer.RendererState;
import io.audiobridge.desktop.handler.AudioChannelHandler;
import io.audiobridge.desktop.session.AudioSession;
import io.audiobridge.desktop.session.SessionManager;
import io.audiobridge.desktop.session.SessionState;
import io.audiobridge.protocol.message.AudioPacket;
import io.audiobridge.protocol.message.HandshakePacket;
import io.audiobridge.protocol.message.HandshakeResponsePacket;
import io.audiobridge.protocol.message.HandshakeResponseStatus;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static io.audiobridge.desktop.audio.wasapi.WasapiAudioRendererTestSupport.Call.CLOSE;
import static io.audiobridge.desktop.audio.wasapi.WasapiAudioRendererTestSupport.Call.STOP;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WasapiSessionIntegrationTest {
    private static final int PERIOD_FRAMES = 480;
    private static final int PREBUFFER_FRAMES = 960;
    private static final int BUFFER_FRAMES = 960;
    private static final int FRAME_BYTES = 4;
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final List<Fixture> fixtures = new ArrayList<>();

    @AfterEach
    void closeFixtures() throws Exception {
        for(Fixture fixture : fixtures) {
            fixture.stream().allowStart();
            fixture.channel().close();
            fixture.channel().runPendingTasks();
            fixture.manager().closeAll();
        }
        for(Fixture fixture : fixtures) {
            fixture.session().rendererTermination().get(
                    TIMEOUT.toMillis(),
                    TimeUnit.MILLISECONDS
            );
            awaitThreadExit(fixture.factory().openThread());
            fixture.channel().finishAndReleaseAll();
        }
    }

    @Test
    void handshakeWaitsForWasapiThenAudioReachesNativeStream() throws Exception {
        Fixture fixture = fixtureWithFakeWasapi();

        fixture.channel().writeInbound(handshake(1));
        fixture.stream().awaitStartEntered();

        assertNull(fixture.channel().readOutbound());

        completeStartup(fixture);
        assertEquals(
                HandshakeResponseStatus.ACCEPTED,
                response(fixture.channel()).status()
        );

        byte[] pcm = patternedPcm(PREBUFFER_FRAMES);
        fixture.channel().writeInbound(audio(pcm));
        fixture.stream().audioReady(PERIOD_FRAMES);
        await(TIMEOUT, () -> !fixture.stream().writes().isEmpty());

        WasapiAudioRendererTestSupport.WriteCall write = fixture.stream().onlyWrite();
        assertAll(
                () -> assertFalse(write.entirelySilent()),
                () -> assertEquals(PERIOD_FRAMES, write.frames()),
                () -> assertTrue(containsNonZeroByte(write.pcm())),
                () -> assertEquals(SessionState.STREAMING, fixture.session().state()),
                () -> assertEquals(pcm.length, fixture.session().metrics().audioBytes()),
                () -> assertTrue(
                        fixture.stream().deviceCallsUseOnly(fixture.factory().openThread())
                ),
                () -> assertTrue(
                        fixture.factory().openThread().getName().startsWith("audiobridge-wasapi-")
                ),
                () -> assertFalse(fixture.factory().openThread() == Thread.currentThread())
        );
    }

    @Test
    void nativeStartupFailureSendsServerErrorThenCloses() throws Exception {
        Fixture fixture = fixtureWithFakeWasapi();
        IllegalStateException startupFailure = new IllegalStateException("native start failed");

        fixture.channel().writeInbound(handshake(2));
        fixture.stream().awaitStartEntered();
        fixture.stream().failStartWith(startupFailure);
        fixture.stream().allowStart();
        fixture.session().rendererTermination().get(
                TIMEOUT.toMillis(),
                TimeUnit.MILLISECONDS
        );
        awaitThreadExit(fixture.factory().openThread());
        fixture.channel().runPendingTasks();

        assertAll(
                () -> assertEquals(
                        HandshakeResponseStatus.SERVER_ERROR,
                        response(fixture.channel()).status()
                ),
                () -> assertFalse(fixture.channel().isOpen()),
                () -> assertEquals(SessionState.FAILED, fixture.session().state()),
                () -> assertEquals(
                        RendererState.FAILED,
                        fixture.session().metrics().renderer().state()
                ),
                () -> assertEquals(0, fixture.stream().callCount(STOP)),
                () -> assertEquals(1, fixture.stream().callCount(CLOSE))
        );
    }

    @Test
    void nativeRuntimeFailureClosesAnAcceptedSessionWithoutBlockingTheEventLoop() throws Exception {
        Fixture fixture = fixtureWithFakeWasapi();

        fixture.channel().writeInbound(handshake(3));
        fixture.stream().awaitStartEntered();
        completeStartup(fixture);
        assertEquals(
                HandshakeResponseStatus.ACCEPTED,
                response(fixture.channel()).status()
        );

        IllegalStateException runtimeFailure = new IllegalStateException("native wait failed");
        fixture.stream().failNextWaitWith(runtimeFailure);
        fixture.session().rendererTermination().get(
                TIMEOUT.toMillis(),
                TimeUnit.MILLISECONDS
        );
        awaitThreadExit(fixture.factory().openThread());
        fixture.channel().runPendingTasks();

        assertAll(
                () -> assertFalse(fixture.channel().isOpen()),
                () -> assertEquals(SessionState.FAILED, fixture.session().state()),
                () -> assertEquals(0, fixture.manager().size()),
                () -> assertEquals(
                        RendererState.FAILED,
                        fixture.session().metrics().renderer().state()
                ),
                () -> assertEquals(1, fixture.stream().callCount(STOP)),
                () -> assertEquals(1, fixture.stream().callCount(CLOSE)),
                () -> assertFalse(fixture.session().metrics().renderer().threadAlive())
        );
    }

    @Test
    void repeatedSessionCloseStopsAndClosesTheNativeStreamOnce() throws Exception {
        Fixture fixture = fixtureWithFakeWasapi();
        fixture.channel().writeInbound(handshake(4));
        fixture.stream().awaitStartEntered();
        completeStartup(fixture);
        response(fixture.channel());

        fixture.channel().close();
        fixture.channel().close();
        fixture.manager().closeAll();
        fixture.manager().closeAll();
        fixture.session().rendererTermination().get(
                TIMEOUT.toMillis(),
                TimeUnit.MILLISECONDS
        );
        awaitThreadExit(fixture.factory().openThread());

        assertAll(
                () -> assertEquals(1, fixture.stream().callCount(STOP)),
                () -> assertEquals(1, fixture.stream().callCount(CLOSE)),
                () -> assertFalse(fixture.session().metrics().renderer().threadAlive())
        );
    }

    private Fixture fixtureWithFakeWasapi() {
        WasapiAudioRendererTestSupport.FakeWasapiStream stream =
                new WasapiAudioRendererTestSupport.FakeWasapiStream(
                        new WasapiStreamInfo(BUFFER_FRAMES, PERIOD_FRAMES, FRAME_BYTES)
                );
        stream.blockBeforeStart();
        WasapiAudioRendererTestSupport.FakeWasapiStreamFactory streamFactory =
                new WasapiAudioRendererTestSupport.FakeWasapiStreamFactory(stream);
        WasapiRendererConfig config = new WasapiRendererConfig(
                PERIOD_FRAMES,
                PREBUFFER_FRAMES,
                true
        );
        WasapiAudioRendererFactory rendererFactory = new WasapiAudioRendererFactory(
                config,
                streamFactory
        );
        SessionManager manager = new SessionManager(rendererFactory);
        EmbeddedChannel channel = new EmbeddedChannel(new AudioChannelHandler(manager));
        AudioSession session = manager.find(channel.id()).orElseThrow();
        Fixture fixture = new Fixture(
                manager,
                channel,
                session,
                stream,
                streamFactory
        );
        fixtures.add(fixture);
        return fixture;
    }

    private static void completeStartup(Fixture fixture) throws Exception {
        fixture.stream().allowStart();
        fixture.stream().awaitAwaitEntered();
        fixture.channel().runPendingTasks();
    }

    private static HandshakeResponsePacket response(EmbeddedChannel channel) {
        return assertInstanceOf(HandshakeResponsePacket.class, channel.readOutbound());
    }

    private static HandshakePacket handshake(long sequence) {
        return new HandshakePacket(sequence, 2, 48_000, (byte) 2, (byte) 16);
    }

    private static AudioPacket audio(byte[] pcm) {
        return new AudioPacket(5, 6, 48_000, (byte) 2, (short) 20, pcm);
    }

    private static byte[] patternedPcm(int frames) {
        byte[] pcm = new byte[Math.multiplyExact(frames, FRAME_BYTES)];
        for(int index = 0; index < pcm.length; index++) {
            pcm[index] = (byte) ((index * 31 + 7) & 0xff);
        }
        return pcm;
    }

    private static boolean containsNonZeroByte(byte[] pcm) {
        for(byte value : pcm) {
            if(value != 0) {
                return true;
            }
        }
        return false;
    }

    private static void awaitThreadExit(Thread thread) throws InterruptedException {
        if(thread != null && thread != Thread.currentThread()) {
            thread.join(TIMEOUT.toMillis());
            assertFalse(thread.isAlive(), "Fake WASAPI renderer thread survived bounded join");
        }
    }

    private static void await(Duration timeout, BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while(!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.onSpinWait();
            Thread.sleep(1);
        }
        assertTrue(condition.getAsBoolean(), "Condition was not met before timeout");
    }

    private record Fixture(
            SessionManager manager,
            EmbeddedChannel channel,
            AudioSession session,
            WasapiAudioRendererTestSupport.FakeWasapiStream stream,
            WasapiAudioRendererTestSupport.FakeWasapiStreamFactory factory
    ) {
    }
}
