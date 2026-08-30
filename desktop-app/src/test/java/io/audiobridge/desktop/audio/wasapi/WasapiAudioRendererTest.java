package io.audiobridge.desktop.audio.wasapi;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.desktop.audio.pipeline.AudioPipeline;
import io.audiobridge.desktop.audio.renderer.AudioRenderer;
import io.audiobridge.desktop.audio.renderer.RendererBackend;
import io.audiobridge.desktop.audio.renderer.RendererMetrics;
import io.audiobridge.desktop.audio.renderer.RendererState;
import io.audiobridge.desktop.audio.wasapi.WasapiAudioRendererTestSupport.Call;
import io.audiobridge.desktop.audio.wasapi.WasapiAudioRendererTestSupport.FakeWasapiStream;
import io.audiobridge.desktop.audio.wasapi.WasapiAudioRendererTestSupport.FakeWasapiStreamFactory;
import io.audiobridge.desktop.audio.wasapi.WasapiAudioRendererTestSupport.WriteCall;
import io.audiobridge.protocol.message.AudioPacket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static io.audiobridge.desktop.audio.wasapi.WasapiAudioRendererTestSupport.awaitGate;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WasapiAudioRendererTest {
    private static final int FRAME_BYTES = PcmAudioFormat.DESKTOP_PCM.frameSizeBytes();
    private static final long TIMEOUT_SECONDS = 5L;

    private final List<Fixture> fixtures = new CopyOnWriteArrayList<>();

    @AfterEach
    void terminateEveryRendererThread() throws Exception {
        for(Fixture fixture : fixtures) {
            fixture.renderer().stop();
            fixture.factory().allowOpen();
            fixture.stream().allowStart();
        }
        for(Fixture fixture : fixtures) {
            fixture.renderer().termination().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            joinOwner(fixture.factory());
            assertAll(
                    () -> assertFalse(fixture.renderer().metrics().threadAlive()),
                    () -> assertFalse(isNamedThreadAlive(fixture.threadName()))
            );
        }
    }

    @Test
    void startCompletesOnlyAfterNativeStreamStarts() throws Exception {
        FakeWasapiStream stream = new FakeWasapiStream(info(960, 480));
        stream.blockBeforeStart();
        Fixture fixture = fixture("readiness", pipeline(4_000), config(480, 480, true), stream);

        CompletableFuture<Void> readiness = fixture.renderer().start();
        stream.awaitStartEntered();

        assertAll(
                () -> assertFalse(readiness.isDone()),
                () -> assertEquals(RendererState.PREBUFFERING, fixture.renderer().metrics().state()),
                () -> assertTrue(fixture.renderer().metrics().threadAlive()),
                () -> assertEquals(
                        List.of(Call.OPEN, Call.INFO, Call.PRIME, Call.START),
                        stream.calls()
                )
        );

        stream.allowStart();
        assertDoesNotThrow(() -> readiness.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));

        RendererMetrics metrics = fixture.renderer().metrics();
        assertAll(
                () -> assertEquals(RendererBackend.WASAPI, metrics.backend()),
                () -> assertEquals(RendererState.PREBUFFERING, metrics.state()),
                () -> assertEquals(480, metrics.enginePeriodFrames()),
                () -> assertEquals(960, metrics.endpointBufferFrames()),
                () -> assertTrue(metrics.startedAtNanos() != 0L),
                () -> assertEquals(0L, metrics.deadlineMissCount()),
                () -> assertEquals(0L, metrics.maximumDeadlineLatenessNanos()),
                () -> assertEquals(fixture.threadName(), fixture.factory().openThread().getName()),
                () -> assertFalse(fixture.factory().openThread().isVirtual())
        );
    }

    @Test
    void audioEventsTransferPcmWithoutChangingBytesAndReuseOneRendererFillArray() throws Exception {
        byte[] source = patternedPcm(10);
        AudioPipeline pipeline = pipeline(32);
        accept(pipeline, source);
        FakeWasapiStream stream = new FakeWasapiStream(info(10, 2));
        stream.audioReady(3);
        stream.audioReady(2);
        stream.audioReady(5);
        stream.requestStopEvent();
        Fixture fixture = fixture("event-data", pipeline, config(2, 2, false), stream);

        fixture.renderer().start().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        awaitTerminationAndThreadExit(fixture);

        List<WriteCall> writes = stream.writes();
        RendererMetrics metrics = fixture.renderer().metrics();
        assertAll(
                () -> assertArrayEquals(source, concatenate(writes)),
                () -> assertEquals(List.of(3, 2, 5), writes.stream().map(WriteCall::frames).toList()),
                () -> assertTrue(writes.stream().noneMatch(WriteCall::entirelySilent)),
                () -> assertEquals(1L, writes.stream().map(WriteCall::scratch).distinct().count()),
                () -> assertEquals(RendererBackend.WASAPI, metrics.backend()),
                () -> assertEquals(RendererState.STOPPED, metrics.state()),
                () -> assertEquals(3L, metrics.renderCycleCount()),
                () -> assertEquals(source.length, metrics.requestedPcmBytes()),
                () -> assertEquals(source.length, metrics.readPcmBytes()),
                () -> assertEquals(0L, metrics.silenceBytes()),
                () -> assertEquals(0L, metrics.deadlineMissCount()),
                () -> assertEquals(0L, metrics.maximumDeadlineLatenessNanos()),
                () -> assertEquals(0, metrics.currentBufferBytes()),
                () -> assertEquals(0, metrics.minimumBufferBytes()),
                () -> assertEquals(7 * FRAME_BYTES, metrics.maximumBufferBytes()),
                () -> assertEquals(16.0, metrics.averageBufferBytes()),
                () -> assertTrue(metrics.startedAtNanos() != 0L),
                () -> assertTrue(metrics.stoppedAtNanos() >= metrics.startedAtNanos()),
                () -> assertNull(metrics.failureReason())
        );
    }

    @Test
    void prebufferEventWritesFlaggedSilenceWithoutConsumingRealPcm() throws Exception {
        AudioPipeline pipeline = pipeline(16);
        accept(pipeline, patternedPcm(1));
        FakeWasapiStream stream = new FakeWasapiStream(info(4, 2));
        stream.audioReady(3);
        stream.requestStopEvent();
        Fixture fixture = fixture("prebuffer-silence", pipeline, config(2, 2, true), stream);

        fixture.renderer().start().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        awaitTerminationAndThreadExit(fixture);

        WriteCall write = stream.onlyWrite();
        RendererMetrics metrics = fixture.renderer().metrics();
        assertAll(
                () -> assertArrayEquals(new byte[3 * FRAME_BYTES], write.pcm()),
                () -> assertTrue(write.entirelySilent()),
                () -> assertEquals(FRAME_BYTES, pipeline.bufferedBytes()),
                () -> assertEquals(1L, metrics.prebufferCycleCount()),
                () -> assertEquals(3L * FRAME_BYTES, metrics.silenceBytes()),
                () -> assertEquals(0L, metrics.readPcmBytes())
        );
    }

    @Test
    void partialUnderflowKeepsRealPrefixZeroFillsSuffixAndIsNotEntirelySilent() throws Exception {
        byte[] source = patternedPcm(2);
        AudioPipeline pipeline = pipeline(16);
        accept(pipeline, source);
        FakeWasapiStream stream = new FakeWasapiStream(info(4, 2));
        stream.audioReady(3);
        stream.requestStopEvent();
        Fixture fixture = fixture("partial-underflow", pipeline, config(2, 2, true), stream);

        fixture.renderer().start().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        awaitTerminationAndThreadExit(fixture);

        byte[] expected = Arrays.copyOf(source, 3 * FRAME_BYTES);
        WriteCall write = stream.onlyWrite();
        RendererMetrics metrics = fixture.renderer().metrics();
        assertAll(
                () -> assertArrayEquals(expected, write.pcm()),
                () -> assertFalse(write.entirelySilent()),
                () -> assertEquals(1L, metrics.underflowCount()),
                () -> assertEquals(1L, metrics.rebufferCount()),
                () -> assertEquals(3L * FRAME_BYTES, metrics.requestedPcmBytes()),
                () -> assertEquals(2L * FRAME_BYTES, metrics.readPcmBytes()),
                () -> assertEquals(FRAME_BYTES, metrics.silenceBytes())
        );
    }

    @Test
    void variableAndZeroAvailabilityProduceOnlyPositiveSizedWrites() throws Exception {
        byte[] source = patternedPcm(10);
        AudioPipeline pipeline = pipeline(32);
        accept(pipeline, source);
        FakeWasapiStream stream = new FakeWasapiStream(info(10, 1));
        stream.audioReady(0);
        stream.audioReady(1);
        stream.audioReady(3);
        stream.audioReady(2);
        stream.audioReady(4);
        stream.requestStopEvent();
        Fixture fixture = fixture("variable-availability", pipeline, config(1, 1, false), stream);

        fixture.renderer().start().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        awaitTerminationAndThreadExit(fixture);

        assertAll(
                () -> assertEquals(
                        List.of(1, 3, 2, 4),
                        stream.writes().stream().map(WriteCall::frames).toList()
                ),
                () -> assertEquals(5, stream.callCount(Call.WRITABLE)),
                () -> assertEquals(4, stream.callCount(Call.WRITE)),
                () -> assertArrayEquals(source, concatenate(stream.writes()))
        );
    }

    @Test
    void repeatedEventsPreserveEveryByteAcrossMoreThanOneHundredThousandFrames() throws Exception {
        int frameCount = 100_123;
        byte[] source = patternedPcm(frameCount);
        AudioPipeline pipeline = pipeline(frameCount);
        accept(pipeline, source);
        FakeWasapiStream stream = new FakeWasapiStream(info(2_048, 480));
        int[] requested = {2_048, 17, 511, 1_024, 3, 997};
        int queuedFrames = 0;
        int requestIndex = 0;
        while(queuedFrames < frameCount) {
            int frames = Math.min(requested[requestIndex % requested.length], frameCount - queuedFrames);
            stream.audioReady(frames);
            queuedFrames += frames;
            requestIndex++;
        }
        stream.requestStopEvent();
        Fixture fixture = fixture("long-integrity", pipeline, config(480, 480, false), stream);

        fixture.renderer().start().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        awaitTerminationAndThreadExit(fixture);

        RendererMetrics metrics = fixture.renderer().metrics();
        assertAll(
                () -> assertArrayEquals(source, concatenate(stream.writes())),
                () -> assertEquals(frameCount, stream.totalWrittenFrames()),
                () -> assertEquals(source.length, metrics.readPcmBytes()),
                () -> assertEquals(source.length, metrics.requestedPcmBytes()),
                () -> assertEquals(0L, metrics.silenceBytes()),
                () -> assertTrue(stream.writes().size() > 100),
                () -> assertEquals(
                        1L,
                        stream.writes().stream().map(WriteCall::scratch).distinct().count()
                )
        );
    }

    @Test
    void stopWhileOpenIsBlockedReturnsImmediatelyAndTerminatesAfterOpenUnblocks() throws Exception {
        FakeWasapiStream stream = new FakeWasapiStream(info(8, 2));
        FakeWasapiStreamFactory factory = new FakeWasapiStreamFactory(stream);
        factory.blockBeforeOpen();
        Fixture fixture = fixture(
                "stop-before-open",
                pipeline(32),
                config(2, 2, true),
                stream,
                factory,
                ignored -> {}
        );
        CompletableFuture<Void> readiness = fixture.renderer().start();
        factory.awaitOpenEntered();

        CompletableFuture<Void> termination = boundedStopCall(fixture.renderer());

        assertFalse(termination.isDone());
        factory.allowOpen();
        awaitTerminationAndThreadExit(fixture);
        assertAll(
                () -> assertTrue(readiness.isCompletedExceptionally()),
                () -> assertEquals(0, stream.callCount(Call.PRIME)),
                () -> assertEquals(0, stream.callCount(Call.START)),
                () -> assertEquals(0, stream.callCount(Call.AWAIT)),
                () -> assertEquals(1, stream.callCount(Call.CLOSE)),
                () -> assertTrue(fixture.reportedFailures().isEmpty()),
                () -> assertEquals(RendererState.STOPPED, fixture.renderer().metrics().state())
        );
    }

    @Test
    void stopDuringNativeStartIsNonBlockingAndCancelsReadinessAfterCleanup() throws Exception {
        FakeWasapiStream stream = new FakeWasapiStream(info(8, 2));
        stream.blockBeforeStart();
        Fixture fixture = fixture("stop-during-start", pipeline(32), config(2, 2, true), stream);
        CompletableFuture<Void> readiness = fixture.renderer().start();
        stream.awaitStartEntered();

        CompletableFuture<Void> termination = boundedStopCall(fixture.renderer());

        assertAll(
                () -> assertFalse(termination.isDone()),
                () -> assertEquals(1, stream.signalStopCount())
        );
        stream.allowStart();
        awaitTerminationAndThreadExit(fixture);
        CancellationException cancellation = assertThrows(
                CancellationException.class,
                readiness::join
        );
        assertAll(
                () -> assertEquals(0, cancellation.getSuppressed().length),
                () -> assertEquals(1, stream.callCount(Call.STOP)),
                () -> assertEquals(1, stream.callCount(Call.CLOSE)),
                () -> assertTrue(fixture.reportedFailures().isEmpty()),
                () -> assertEquals(RendererState.STOPPED, fixture.renderer().metrics().state())
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("stopWinningCleanupFailureCases")
    void stopWinningNativeStartKeepsCancellationPrimaryAcrossCleanupFailures(
            String ignoredCaseName,
            boolean stopFails,
            boolean closeFails
    ) throws Exception {
        IllegalStateException stopFailure = new IllegalStateException("stop cleanup failed");
        IllegalStateException closeFailure = new IllegalStateException("close cleanup failed");
        FakeWasapiStream stream = new FakeWasapiStream(info(8, 2));
        stream.blockBeforeStart();
        if(stopFails) {
            stream.failStopWith(stopFailure);
        }
        if(closeFails) {
            stream.failCloseWith(closeFailure);
        }
        Fixture fixture = fixture(
                "stop-wins-cleanup",
                pipeline(32),
                config(2, 2, true),
                stream
        );
        CompletableFuture<Void> readiness = fixture.renderer().start();
        stream.awaitStartEntered();

        CompletableFuture<Void> termination = boundedStopCall(fixture.renderer());
        stream.allowStart();
        awaitTerminationAndThreadExit(fixture);
        CancellationException cancellation = assertThrows(
                CancellationException.class,
                readiness::join
        );
        Throwable[] expectedSuppressed = stopFails && closeFails
                ? new Throwable[]{stopFailure, closeFailure}
                : stopFails ? new Throwable[]{stopFailure} : new Throwable[]{closeFailure};

        assertAll(
                () -> assertSame(termination, fixture.renderer().termination()),
                () -> assertFalse(termination.isCompletedExceptionally()),
                () -> assertArrayEquals(expectedSuppressed, cancellation.getSuppressed()),
                () -> assertTrue(fixture.reportedFailures().isEmpty()),
                () -> assertEquals(1, stream.callCount(Call.STOP)),
                () -> assertEquals(1, stream.callCount(Call.CLOSE)),
                () -> assertFalse(fixture.renderer().metrics().threadAlive())
        );
    }

    private static Stream<Arguments> stopWinningCleanupFailureCases() {
        return Stream.of(
                Arguments.of("stop failure", true, false),
                Arguments.of("close failure", false, true),
                Arguments.of("stop then close failures", true, true)
        );
    }

    @Test
    void stopWhileWaitingSignalsOnlyThePublishedStreamAndCompletesCleanup() throws Exception {
        FakeWasapiStream stream = new FakeWasapiStream(info(8, 2));
        Fixture fixture = fixture("stop-while-waiting", pipeline(32), config(2, 2, true), stream);
        fixture.renderer().start().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        stream.awaitAwaitEntered();

        CompletableFuture<Void> firstStop = boundedStopCall(fixture.renderer());
        CompletableFuture<Void> secondStop = fixture.renderer().stop();
        awaitTerminationAndThreadExit(fixture);

        assertAll(
                () -> assertSame(firstStop, secondStop),
                () -> assertSame(firstStop, fixture.renderer().termination()),
                () -> assertEquals(1, stream.signalStopCount()),
                () -> assertEquals(1, stream.callCount(Call.STOP)),
                () -> assertEquals(1, stream.callCount(Call.CLOSE)),
                () -> assertTrue(stream.deviceCallsUseOnly(fixture.factory().openThread()))
        );
    }

    @Test
    void signalStopFailureDoesNotEscapeAndBoundedAwaitFallbackCompletesCleanup() throws Exception {
        IllegalStateException signalFailure = new IllegalStateException("SetEvent failed");
        FakeWasapiStream stream = new FakeWasapiStream(info(8, 2));
        Fixture fixture = fixture("signal-stop-failure", pipeline(32), config(2, 2, true), stream);
        fixture.renderer().start().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        stream.awaitAwaitEntered();
        stream.failNextSignalStopWith(signalFailure);

        try {
            CompletableFuture<Void> termination = assertDoesNotThrow(fixture.renderer()::stop);
            assertFalse(termination.isDone());
            awaitTerminationAndThreadExit(fixture);

            assertAll(
                    () -> assertSame(termination, fixture.renderer().termination()),
                    () -> assertEquals(1, stream.signalStopCount()),
                    () -> assertEquals(List.of(signalFailure), fixture.reportedFailures()),
                    () -> assertEquals(RendererState.FAILED, fixture.renderer().metrics().state()),
                    () -> assertTrue(
                            fixture.renderer().metrics().failureReason().contains("SetEvent failed")
                    )
            );
        } finally {
            stream.requestStopEvent();
        }
    }

    @Test
    void repeatedStartAndStopUseExactlyOneNamedPlatformThread() throws Exception {
        FakeWasapiStream stream = new FakeWasapiStream(info(8, 2));
        Fixture fixture = fixture("repeat-lifecycle", pipeline(32), config(2, 2, true), stream);

        CompletableFuture<Void> firstStart = fixture.renderer().start();
        CompletableFuture<Void> secondStart = fixture.renderer().start();
        CompletableFuture<Void> thirdStart = fixture.renderer().start();
        firstStart.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        stream.awaitAwaitEntered();
        CompletableFuture<Void> firstStop = fixture.renderer().stop();
        CompletableFuture<Void> secondStop = fixture.renderer().stop();
        CompletableFuture<Void> thirdStop = fixture.renderer().stop();
        awaitTerminationAndThreadExit(fixture);

        assertAll(
                () -> assertSame(firstStart, secondStart),
                () -> assertSame(firstStart, thirdStart),
                () -> assertSame(firstStop, secondStop),
                () -> assertSame(firstStop, thirdStop),
                () -> assertEquals(1, fixture.factory().openCount()),
                () -> assertEquals(1, stream.callCount(Call.START)),
                () -> assertEquals(1, stream.signalStopCount()),
                () -> assertEquals(fixture.threadName(), fixture.factory().openThread().getName()),
                () -> assertFalse(fixture.factory().openThread().isVirtual()),
                () -> assertFalse(isNamedThreadAlive(fixture.threadName()))
        );
    }

    @Test
    void stopBeforeStartNeverOpensAStreamAndCompletesAllLifecycleFutures() throws Exception {
        FakeWasapiStream stream = new FakeWasapiStream(info(8, 2));
        Fixture fixture = fixture("stop-before-start", pipeline(32), config(2, 2, true), stream);

        CompletableFuture<Void> termination = fixture.renderer().stop();
        CompletableFuture<Void> readiness = fixture.renderer().start();

        assertAll(
                () -> assertSame(termination, fixture.renderer().stop()),
                () -> assertSame(termination, fixture.renderer().termination()),
                () -> assertTrue(termination.isDone()),
                () -> assertFalse(termination.isCompletedExceptionally()),
                () -> assertTrue(readiness.isCompletedExceptionally()),
                () -> assertEquals(0, fixture.factory().openCount()),
                () -> assertEquals(RendererState.STOPPED, fixture.renderer().metrics().state()),
                () -> assertFalse(fixture.renderer().metrics().threadAlive())
        );
    }

    @Test
    void initializationFailureFailsReadinessWithoutCallingRuntimeListener() throws Exception {
        IllegalStateException failure = new IllegalStateException("endpoint initialization failed");
        FakeWasapiStream stream = new FakeWasapiStream(info(8, 2));
        FakeWasapiStreamFactory factory = new FakeWasapiStreamFactory(stream);
        factory.failOpenWith(failure);
        Fixture fixture = fixture(
                "open-failure",
                pipeline(32),
                config(2, 2, true),
                stream,
                factory,
                ignored -> {}
        );

        CompletableFuture<Void> readiness = fixture.renderer().start();
        assertFutureFailsWith(readiness, failure);
        awaitTerminationAndThreadExit(fixture);

        RendererMetrics metrics = fixture.renderer().metrics();
        assertAll(
                () -> assertEquals(RendererState.FAILED, metrics.state()),
                () -> assertFalse(metrics.threadAlive()),
                () -> assertTrue(metrics.failureReason().contains("endpoint initialization failed")),
                () -> assertTrue(fixture.reportedFailures().isEmpty()),
                () -> assertEquals(0, stream.callCount(Call.CLOSE))
        );
    }

    @Test
    void nativeStartFailureFailsReadinessAndSuppressesCloseFailureWithoutRuntimeNotification()
            throws Exception {
        IllegalStateException startFailure = new IllegalStateException("native start failed");
        IllegalStateException closeFailure = new IllegalStateException("close failed");
        FakeWasapiStream stream = new FakeWasapiStream(info(8, 2));
        stream.failStartWith(startFailure);
        stream.failCloseWith(closeFailure);
        Fixture fixture = fixture("start-failure", pipeline(32), config(2, 2, true), stream);

        CompletableFuture<Void> readiness = fixture.renderer().start();
        assertFutureFailsWith(readiness, startFailure);
        awaitTerminationAndThreadExit(fixture);

        assertAll(
                () -> assertArrayEquals(
                        new Throwable[]{closeFailure},
                        startFailure.getSuppressed()
                ),
                () -> assertTrue(fixture.reportedFailures().isEmpty()),
                () -> assertEquals(RendererState.FAILED, fixture.renderer().metrics().state()),
                () -> assertEquals(1, stream.callCount(Call.CLOSE))
        );
    }

    @Test
    void runtimeDeviceInvalidationReportsExactlyOnceAfterReadiness() throws Exception {
        IllegalStateException failure = new IllegalStateException("device invalidated");
        FakeWasapiStream stream = new FakeWasapiStream(info(8, 2));
        stream.audioReadyThenFailWritable(failure);
        Fixture fixture = fixture("device-invalidation", pipeline(32), config(2, 2, true), stream);

        fixture.renderer().start().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        awaitTerminationAndThreadExit(fixture);

        assertAll(
                () -> assertEquals(List.of(failure), fixture.reportedFailures()),
                () -> assertEquals(RendererState.FAILED, fixture.renderer().metrics().state()),
                () -> assertTrue(
                        fixture.renderer().metrics().failureReason().contains("device invalidated")
                ),
                () -> assertFalse(fixture.renderer().termination().isCompletedExceptionally())
        );
    }

    @Test
    void waitFailureReportsExactlyOnceAndStillCompletesTerminationNormally() throws Exception {
        IllegalStateException failure = new IllegalStateException("native wait failed");
        FakeWasapiStream stream = new FakeWasapiStream(info(8, 2));
        stream.failNextWaitWith(failure);
        Fixture fixture = fixture("wait-failure", pipeline(32), config(2, 2, true), stream);

        fixture.renderer().start().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        awaitTerminationAndThreadExit(fixture);

        assertAll(
                () -> assertEquals(List.of(failure), fixture.reportedFailures()),
                () -> assertEquals(RendererState.FAILED, fixture.renderer().metrics().state()),
                () -> assertFalse(fixture.renderer().termination().isCompletedExceptionally()),
                () -> assertEquals(1, stream.callCount(Call.STOP)),
                () -> assertEquals(1, stream.callCount(Call.CLOSE))
        );
    }

    @Test
    void writeFailureFailsPendingFillInsteadOfCommittingItsCounters() throws Exception {
        IllegalStateException failure = new IllegalStateException("endpoint write failed");
        AudioPipeline pipeline = pipeline(32);
        accept(pipeline, patternedPcm(4));
        FakeWasapiStream stream = new FakeWasapiStream(info(8, 2));
        stream.failNextWriteWith(failure);
        stream.audioReady(4);
        Fixture fixture = fixture("write-failure", pipeline, config(2, 2, false), stream);

        fixture.renderer().start().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        awaitTerminationAndThreadExit(fixture);

        RendererMetrics metrics = fixture.renderer().metrics();
        assertAll(
                () -> assertEquals(List.of(failure), fixture.reportedFailures()),
                () -> assertEquals(RendererState.FAILED, metrics.state()),
                () -> assertEquals(0L, metrics.renderCycleCount()),
                () -> assertEquals(0L, metrics.requestedPcmBytes()),
                () -> assertEquals(0L, metrics.readPcmBytes()),
                () -> assertTrue(metrics.failureReason().contains("endpoint write failed"))
        );
    }

    @Test
    void throwingFailureListenerIsSuppressedOntoTheFirstRuntimeFailure() throws Exception {
        IllegalStateException waitFailure = new IllegalStateException("wait failed first");
        IllegalArgumentException listenerFailure = new IllegalArgumentException("listener failed");
        FakeWasapiStream stream = new FakeWasapiStream(info(8, 2));
        stream.failNextWaitWith(waitFailure);
        Fixture fixture = fixture(
                "listener-failure",
                pipeline(32),
                config(2, 2, true),
                stream,
                new FakeWasapiStreamFactory(stream),
                failure -> {
                    throw listenerFailure;
                }
        );

        fixture.renderer().start().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        awaitTerminationAndThreadExit(fixture);

        assertAll(
                () -> assertArrayEquals(
                        new Throwable[]{listenerFailure},
                        waitFailure.getSuppressed()
                ),
                () -> assertEquals(RendererState.FAILED, fixture.renderer().metrics().state()),
                () -> assertFalse(fixture.renderer().termination().isCompletedExceptionally())
        );
    }

    @Test
    void blockingRuntimeFailureListenerKeepsThreadLivenessTrueUntilItReturns() throws Exception {
        IllegalStateException waitFailure = new IllegalStateException("wait failed");
        CountDownLatch listenerEntered = new CountDownLatch(1);
        CountDownLatch releaseListener = new CountDownLatch(1);
        FakeWasapiStream stream = new FakeWasapiStream(info(8, 2));
        stream.failNextWaitWith(waitFailure);
        Fixture fixture = fixture(
                "blocking-listener",
                pipeline(32),
                config(2, 2, true),
                stream,
                new FakeWasapiStreamFactory(stream),
                failure -> {
                    listenerEntered.countDown();
                    awaitGate(releaseListener, "failure listener");
                }
        );

        fixture.renderer().start().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertTrue(listenerEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        try {
            assertAll(
                    () -> assertTrue(fixture.renderer().metrics().threadAlive()),
                    () -> assertFalse(fixture.renderer().termination().isDone()),
                    () -> assertEquals(List.of(waitFailure), fixture.reportedFailures())
            );
        } finally {
            releaseListener.countDown();
        }
        awaitTerminationAndThreadExit(fixture);
    }

    @Test
    void cleanupFailuresAreSuppressedInOrderOntoTheRuntimeFailure() throws Exception {
        IllegalStateException waitFailure = new IllegalStateException("wait primary");
        IllegalStateException stopFailure = new IllegalStateException("stop cleanup");
        IllegalStateException closeFailure = new IllegalStateException("close cleanup");
        FakeWasapiStream stream = new FakeWasapiStream(info(8, 2));
        stream.failNextWaitWith(waitFailure);
        stream.failStopWith(stopFailure);
        stream.failCloseWith(closeFailure);
        Fixture fixture = fixture("cleanup-suppression", pipeline(32), config(2, 2, true), stream);

        fixture.renderer().start().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        awaitTerminationAndThreadExit(fixture);

        assertAll(
                () -> assertEquals(List.of(waitFailure), fixture.reportedFailures()),
                () -> assertArrayEquals(
                        new Throwable[]{stopFailure, closeFailure},
                        waitFailure.getSuppressed()
                ),
                () -> assertEquals(RendererState.FAILED, fixture.renderer().metrics().state()),
                () -> assertFalse(fixture.renderer().termination().isCompletedExceptionally())
        );
    }

    @Test
    void factoryCreatesRendererWithItsConfiguredStreamFactoryAndConfig() throws Exception {
        FakeWasapiStream stream = new FakeWasapiStream(info(16, 4));
        stream.requestStopEvent();
        FakeWasapiStreamFactory streamFactory = new FakeWasapiStreamFactory(stream);
        WasapiRendererConfig config = config(4, 4, false);
        WasapiAudioRendererFactory factory = new WasapiAudioRendererFactory(config, streamFactory);
        AudioPipeline pipeline = pipeline(32);
        String sessionId = uniqueSession("factory");

        AudioRenderer created = factory.create(sessionId, pipeline, ignored -> {});
        WasapiAudioRenderer renderer = assertInstanceOf(WasapiAudioRenderer.class, created);
        Fixture fixture = register(
                sessionId,
                renderer,
                stream,
                streamFactory,
                new CopyOnWriteArrayList<>()
        );
        renderer.start().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        awaitTerminationAndThreadExit(fixture);

        assertAll(
                () -> assertEquals(config, streamFactory.openedConfig()),
                () -> assertEquals(PcmAudioFormat.DESKTOP_PCM, streamFactory.openedFormat()),
                () -> assertEquals(4, renderer.metrics().enginePeriodFrames()),
                () -> assertEquals(16, renderer.metrics().endpointBufferFrames())
        );
    }

    private Fixture fixture(
            String sessionLabel,
            AudioPipeline pipeline,
            WasapiRendererConfig config,
            FakeWasapiStream stream
    ) {
        return fixture(
                sessionLabel,
                pipeline,
                config,
                stream,
                new FakeWasapiStreamFactory(stream),
                null
        );
    }

    private Fixture fixture(
            String sessionLabel,
            AudioPipeline pipeline,
            WasapiRendererConfig config,
            FakeWasapiStream stream,
            FakeWasapiStreamFactory factory,
            Consumer<Throwable> customListener
    ) {
        String sessionId = uniqueSession(sessionLabel);
        List<Throwable> reportedFailures = new CopyOnWriteArrayList<>();
        Consumer<Throwable> listener = customListener == null
                ? reportedFailures::add
                : failure -> {
                    reportedFailures.add(failure);
                    customListener.accept(failure);
                };
        WasapiAudioRenderer renderer = new WasapiAudioRenderer(
                sessionId,
                pipeline,
                config,
                factory,
                listener
        );
        return register(sessionId, renderer, stream, factory, reportedFailures);
    }

    private Fixture register(
            String sessionId,
            WasapiAudioRenderer renderer,
            FakeWasapiStream stream,
            FakeWasapiStreamFactory factory,
            List<Throwable> reportedFailures
    ) {
        Fixture fixture = new Fixture(
                renderer,
                stream,
                factory,
                reportedFailures,
                "audiobridge-wasapi-" + sessionId
        );
        fixtures.add(fixture);
        return fixture;
    }

    private static CompletableFuture<Void> boundedStopCall(AudioRenderer renderer) throws Exception {
        CompletableFuture<CompletableFuture<Void>> invocation = CompletableFuture.supplyAsync(
                renderer::stop
        );
        return invocation.get(1, TimeUnit.SECONDS);
    }

    private static void awaitTerminationAndThreadExit(Fixture fixture) throws Exception {
        assertDoesNotThrow(
                () -> fixture.renderer().termination().get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        );
        joinOwner(fixture.factory());
        assertAll(
                () -> assertFalse(fixture.renderer().metrics().threadAlive()),
                () -> assertFalse(isNamedThreadAlive(fixture.threadName()))
        );
    }

    private static void joinOwner(FakeWasapiStreamFactory factory) throws InterruptedException {
        Thread owner = factory.openThread();
        if(owner != null && owner != Thread.currentThread()) {
            owner.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
            assertFalse(owner.isAlive(), "Renderer owner thread survived bounded join");
        }
    }

    private static void assertFutureFailsWith(
            CompletableFuture<Void> future,
            Throwable expected
    ) {
        ExecutionException failure = assertThrows(
                ExecutionException.class,
                () -> future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        );
        assertSame(expected, failure.getCause());
    }

    private static boolean isNamedThreadAlive(String name) {
        return Thread.getAllStackTraces().keySet().stream()
                .anyMatch(thread -> thread.isAlive() && thread.getName().equals(name));
    }

    private static byte[] concatenate(List<WriteCall> writes) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        writes.forEach(write -> bytes.writeBytes(write.pcm()));
        return bytes.toByteArray();
    }

    private static WasapiRendererConfig config(
            int periodFrames,
            int prebufferFrames,
            boolean rebufferOnUnderflow
    ) {
        return new WasapiRendererConfig(periodFrames, prebufferFrames, rebufferOnUnderflow);
    }

    private static WasapiStreamInfo info(int bufferFrames, int periodFrames) {
        return new WasapiStreamInfo(bufferFrames, periodFrames, FRAME_BYTES);
    }

    private static AudioPipeline pipeline(int capacityFrames) {
        AudioPipeline pipeline = new AudioPipeline(
                PcmAudioFormat.DESKTOP_PCM,
                Math.multiplyExact(capacityFrames, FRAME_BYTES)
        );
        pipeline.start();
        return pipeline;
    }

    private static void accept(AudioPipeline pipeline, byte[] pcm) {
        if(pipeline.bufferedBytes() != 0) {
            throw new IllegalArgumentException("Test pipeline must be empty before preloading PCM");
        }
        if(pcm.length > pipeline.capacityBytes()) {
            throw new IllegalArgumentException("Test PCM must fit in the pipeline capacity");
        }
        int canonicalPacketBytes = 3_840;
        int prefixBytes = Math.floorMod(-pcm.length, canonicalPacketBytes);
        byte[] padded = new byte[Math.addExact(prefixBytes, pcm.length)];
        System.arraycopy(pcm, 0, padded, prefixBytes, pcm.length);
        long sequence = 1L;
        for(int offset = 0; offset < padded.length; offset += canonicalPacketBytes) {
            pipeline.accept(new AudioPacket(
                    sequence,
                    sequence,
                    48_000,
                    (byte) 2,
                    (short) 20,
                    Arrays.copyOfRange(padded, offset, offset + canonicalPacketBytes)
            ));
            sequence++;
        }
        int excessBytes = pipeline.bufferedBytes() - pcm.length;
        if(excessBytes > 0) {
            byte[] discarded = new byte[excessBytes];
            int read = pipeline.read(discarded, 0, discarded.length);
            if(read != discarded.length) {
                throw new AssertionError("Could not remove canonical test-packet padding");
            }
        }
    }

    private static byte[] patternedPcm(int frames) {
        byte[] pcm = new byte[Math.multiplyExact(frames, FRAME_BYTES)];
        for(int index = 0; index < pcm.length; index++) {
            pcm[index] = (byte) ((index * 31 + 7) & 0xff);
        }
        return pcm;
    }

    private static String uniqueSession(String label) {
        return label + "-" + UUID.randomUUID();
    }

    private record Fixture(
            WasapiAudioRenderer renderer,
            FakeWasapiStream stream,
            FakeWasapiStreamFactory factory,
            List<Throwable> reportedFailures,
            String threadName
    ) {
    }

}
