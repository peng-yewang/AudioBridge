package io.audiobridge.desktop.session;

import io.audiobridge.desktop.audio.pipeline.AudioPipeline;
import io.audiobridge.desktop.audio.renderer.AudioRendererFactory;
import io.audiobridge.desktop.audio.renderer.ControllableAudioRenderer;
import io.audiobridge.desktop.handler.AudioChannelHandler;
import io.audiobridge.protocol.message.AudioPacket;
import io.audiobridge.protocol.message.ControlPacket;
import io.audiobridge.protocol.message.HandshakePacket;
import io.audiobridge.protocol.message.HandshakeResponsePacket;
import io.audiobridge.protocol.message.HandshakeResponseStatus;
import io.audiobridge.protocol.message.HeartbeatPacket;
import io.netty.channel.Channel;
import io.netty.channel.DefaultChannelPromise;
import io.netty.channel.DefaultChannelId;
import io.netty.channel.EventLoop;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionManagerTest {

    @Test
    void noResponseHasNoHandshakeDecisionAndGuardsAccessor() {
        SessionRouteResult result = SessionRouteResult.noResponse();

        assertSame(result, SessionRouteResult.noResponse());
        assertFalse(result.hasHandshakeDecision());
        assertFalse(result.hasPendingHandshake());
        assertThrows(IllegalStateException.class, result::handshakeDecision);
        assertThrows(IllegalStateException.class, result::pendingHandshake);
    }

    @Test
    void managerCompletesOnlyTheMatchingPendingHandshake() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        EmbeddedChannel channel = new EmbeddedChannel();
        AudioSession session = manager.open(channel);

        SessionRouteResult result = manager.route(channel.id(), handshake());
        PendingHandshake pending = result.pendingHandshake();

        assertTrue(manager.completeHandshake(
                channel.id(),
                pending.requestSequence() + 1,
                null
        ).isEmpty());
        assertEquals(SessionState.NEGOTIATING, session.state());
        renderer.completeStart();

        assertEquals(
                HandshakeResponseStatus.ACCEPTED,
                manager.completeHandshake(channel.id(), pending.requestSequence(), null)
                        .orElseThrow()
                        .status()
        );
        assertEquals(SessionState.READY, session.state());
        manager.channelInactive(channel.id());
        renderer.completeTermination();
        channel.finishAndReleaseAll();
    }

    @Test
    void closeAllWaitsForInFlightOpenPublicationAndOwnsItsShutdown() throws Exception {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        CountDownLatch factoryEntered = new CountDownLatch(1);
        CountDownLatch releaseFactory = new CountDownLatch(1);
        SessionManager manager = new SessionManager((sessionId, pipeline, failureListener) -> {
            factoryEntered.countDown();
            awaitFactoryRelease(releaseFactory);
            renderer.observe(pipeline);
            renderer.attachFailureListener(failureListener);
            return renderer;
        });
        EmbeddedChannel channel = new EmbeddedChannel();
        ExecutorService callers = Executors.newFixedThreadPool(2);
        Future<AudioSession> opening = callers.submit(() -> manager.open(channel));
        assertTrue(factoryEntered.await(2, TimeUnit.SECONDS));
        Future<CompletableFuture<Void>> closing = callers.submit(manager::closeAll);

        try {
            assertThrows(
                    TimeoutException.class,
                    () -> closing.get(250, TimeUnit.MILLISECONDS)
            );
            releaseFactory.countDown();
            AudioSession session = opening.get(2, TimeUnit.SECONDS);
            CompletableFuture<Void> shutdown = closing.get(2, TimeUnit.SECONDS);
            channel.runPendingTasks();

            assertFalse(shutdown.isDone());
            renderer.completeTermination();
            shutdown.join();

            assertEquals(SessionState.CLOSED, session.state());
            assertEquals(0, manager.size());
            assertFalse(channel.isOpen());
        } finally {
            releaseFactory.countDown();
            renderer.completeTermination();
            try {
                opening.get(2, TimeUnit.SECONDS);
                CompletableFuture<Void> cleanup = manager.closeAll();
                channel.runPendingTasks();
                cleanup.handle((ignored, failure) -> null).join();
            } catch(Exception ignored) {
                // Preserve the original assertion while releasing test resources.
            }
            callers.shutdownNow();
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void openAfterCloseAllClosesChannelWithoutCallingFactoryOrPublishingSession() {
        AtomicInteger factoryCalls = new AtomicInteger();
        SessionManager manager = new SessionManager((sessionId, pipeline, failureListener) -> {
            factoryCalls.incrementAndGet();
            throw new AssertionError("Renderer factory called after shutdown admission closed");
        });
        manager.closeAll().join();
        EmbeddedChannel channel = new EmbeddedChannel();

        try {
            IllegalStateException rejection = assertThrows(
                    IllegalStateException.class,
                    () -> manager.open(channel)
            );

            assertTrue(rejection.getMessage().contains("shutting down"));
            assertEquals(0, factoryCalls.get());
            assertEquals(0, manager.size());
            assertFalse(channel.isOpen());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void managesAndRoutesASessionByChannelId() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        EmbeddedChannel channel = new EmbeddedChannel();

        AudioSession session = manager.open(channel);
        assertSame(session, manager.find(channel.id()).orElseThrow());
        SessionRouteResult handshakeResult = manager.route(channel.id(), handshake());
        PendingHandshake pending = handshakeResult.pendingHandshake();
        HandshakeDecision decision = manager.completeHandshake(
                channel.id(),
                pending.requestSequence(),
                null
        ).orElseThrow();
        assertEquals(HandshakeResponseStatus.ACCEPTED, decision.status());

        SessionRouteResult heartbeatResult = manager.route(
                channel.id(),
                new HeartbeatPacket(2, 3)
        );
        SessionRouteResult audioResult = manager.route(channel.id(), audio());
        SessionRouteResult controlResult = manager.route(channel.id(), new ControlPacket(
                4,
                5,
                ControlPacket.ControlCommand.START
        ));
        assertSame(SessionRouteResult.noResponse(), heartbeatResult);
        assertSame(SessionRouteResult.noResponse(), audioResult);
        assertSame(SessionRouteResult.noResponse(), controlResult);

        assertEquals(SessionState.STREAMING, session.state());
        assertEquals(1, session.metrics().heartbeatPacketCount());
        assertEquals(1, session.metrics().ignoredControlPacketCount());
        manager.channelInactive(channel.id());
        assertEquals(SessionState.CLOSED, session.state());
        assertEquals(0, manager.size());
        renderer.completeTermination();
        channel.finishAndReleaseAll();
    }

    @Test
    void rejectsInboundHandshakeResponseAsProtocolDirectionError() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        EmbeddedChannel channel = new EmbeddedChannel();
        AudioSession session = manager.open(channel);

        try {
            SessionException error = assertThrows(
                    SessionException.class,
                    () -> manager.route(channel.id(), new HandshakeResponsePacket(
                            1,
                            2,
                            3,
                            HandshakeResponseStatus.ACCEPTED,
                            48_000,
                            (byte) 2,
                            (byte) 16
                    ))
            );

            assertTrue(error.getMessage().contains("direction"));
            assertEquals(SessionState.FAILED, session.state());
            assertEquals(1, session.metrics().protocolErrorCount());
            assertFalse(session.pipeline().metrics().running());
            assertTrue(renderer.stopCount() >= 1);
        } finally {
            renderer.completeTermination();
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void closeAllDoesNotCompleteUntilChannelAndRendererHaveTerminated() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        EmbeddedChannel channel = new EmbeddedChannel();
        AudioSession session = manager.open(channel);
        acceptHandshake(manager, channel);

        CompletableFuture<Void> close = manager.closeAll();
        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertEquals(SessionState.CLOSED, session.state());
        assertFalse(close.isDone());

        renderer.completeTermination();
        close.join();

        assertTrue(close.isDone());
        channel.finishAndReleaseAll();
    }

    @Test
    void channelInactiveWinningAfterCloseAllSnapshotStillReportsRendererFailure() {
        IllegalStateException rendererFailure =
                new IllegalStateException("renderer termination failed");
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        EmbeddedChannel channel = new EmbeddedChannel();
        AudioSession session = manager.open(channel);

        CompletableFuture<Void> close = manager.closeAll();
        manager.channelInactive(channel.id());
        channel.runPendingTasks();

        try {
            assertEquals(SessionState.CLOSED, session.state());
            assertEquals(0, manager.size());
            assertFalse(close.isDone());

            renderer.failTermination(rendererFailure);
            CompletionException aggregate = assertThrows(CompletionException.class, close::join);
            assertSame(rendererFailure, aggregate.getCause());
        } finally {
            renderer.completeTermination();
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void concurrentCloseAllCallsShareOneDelayedChannelFailure() {
        IllegalArgumentException closeFailure = new IllegalArgumentException("close failed");
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        ControllableCloseChannel boundary = new ControllableCloseChannel();
        AudioSession session = manager.open(boundary.channel());

        CompletableFuture<Void> first = manager.closeAll();
        CompletableFuture<Void> second = manager.closeAll();
        boundary.runPendingTasks();

        try {
            assertEquals(1, boundary.closeCount());
            assertFalse(first.isDone());
            assertFalse(second.isDone());

            renderer.completeTermination();
            assertFalse(first.isDone());
            assertFalse(second.isDone());

            boundary.failClose(closeFailure);
            boundary.runPendingTasks();
            CompletionException firstFailure = assertThrows(CompletionException.class, first::join);
            CompletionException secondFailure = assertThrows(
                    CompletionException.class,
                    second::join
            );

            assertSame(closeFailure, firstFailure.getCause());
            assertSame(closeFailure, secondFailure.getCause());
            assertEquals(SessionState.CLOSED, session.state());
        } finally {
            renderer.completeTermination();
            boundary.failClose(closeFailure);
            boundary.runPendingTasks();
            boundary.finishAndReleaseAll();
        }
    }

    @Test
    void closeAllExecuteRejectionRunsFailSafeAndAggregatesEveryFailure() {
        RejectedExecutionException schedulingFailure =
                new RejectedExecutionException("event loop rejected close");
        IllegalStateException stopFailure = new IllegalStateException("stop failed");
        IllegalArgumentException closeFailure = new IllegalArgumentException("close failed");
        UnsupportedOperationException rendererFailure =
                new UnsupportedOperationException("renderer termination failed");
        ControllableAudioRenderer renderer = new ControllableAudioRenderer()
                .failStopWith(stopFailure);
        SessionManager manager = new SessionManager(factory(renderer));
        ControllableCloseChannel boundary = new ControllableCloseChannel();
        AudioSession session = manager.open(boundary.channel());
        acceptHandshake(manager, boundary.channel());
        boundary.rejectExecuteWith(schedulingFailure);

        CompletableFuture<Void> close = manager.closeAll();

        try {
            assertEquals(0, manager.size());
            assertFalse(session.pipeline().metrics().running());
            assertEquals(1, boundary.closeCount());
            assertFalse(close.isDone());

            renderer.failTermination(rendererFailure);
            assertFalse(close.isDone());

            boundary.failClose(closeFailure);
            boundary.runPendingTasks();
            CompletionException aggregate = assertThrows(CompletionException.class, close::join);

            assertSame(schedulingFailure, aggregate.getCause());
            assertEquals(
                    List.of(stopFailure, closeFailure, rendererFailure),
                    List.of(schedulingFailure.getSuppressed())
            );
            assertEquals(SessionState.CLOSED, session.state());
        } finally {
            boundary.allowExecute();
            renderer.completeTermination();
            boundary.failClose(closeFailure);
            boundary.runPendingTasks();
            boundary.finishAndReleaseAll();
        }
    }

    @Test
    void rendererFailureExecuteRejectionFailsSafeAndSharesShutdownFailures() {
        IllegalStateException rendererFailure = new IllegalStateException("render loop failed");
        RejectedExecutionException schedulingFailure =
                new RejectedExecutionException("event loop rejected renderer failure");
        IllegalArgumentException closeFailure = new IllegalArgumentException("close failed");
        UnsupportedOperationException terminationFailure =
                new UnsupportedOperationException("renderer termination failed");
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        ControllableCloseChannel boundary = new ControllableCloseChannel();
        AudioSession session = manager.open(boundary.channel());
        acceptHandshake(manager, boundary.channel());
        boundary.rejectExecuteWith(schedulingFailure);

        try {
            assertDoesNotThrow(() -> renderer.reportFailure(rendererFailure));

            assertEquals(SessionState.FAILED, session.state());
            assertEquals(1, session.metrics().pipelineErrorCount());
            assertFalse(session.pipeline().metrics().running());
            assertTrue(renderer.stopCount() >= 1);
            assertEquals(0, manager.size());
            assertEquals(1, boundary.closeCount());

            CompletableFuture<Void> close = manager.closeAll();
            assertFalse(close.isDone());
            renderer.failTermination(terminationFailure);
            assertFalse(close.isDone());

            boundary.failClose(closeFailure);
            boundary.runPendingTasks();
            CompletionException aggregate = assertThrows(CompletionException.class, close::join);

            assertSame(rendererFailure, aggregate.getCause());
            assertEquals(
                    List.of(schedulingFailure, closeFailure, terminationFailure),
                    List.of(rendererFailure.getSuppressed())
            );
            assertEquals(SessionState.FAILED, session.state());
        } finally {
            boundary.allowExecute();
            renderer.completeTermination();
            boundary.failClose(closeFailure);
            boundary.runPendingTasks();
            CompletableFuture<Void> cleanup = manager.closeAll();
            boundary.runPendingTasks();
            cleanup.handle((ignored, failure) -> null).join();
            boundary.finishAndReleaseAll();
        }
    }

    @Test
    void synchronousFactoryRendererFailureDoesNotRequireEventLoopScheduling() {
        IllegalStateException rendererFailure = new IllegalStateException(
                "factory-time renderer failure"
        );
        RejectedExecutionException schedulingFailure = new RejectedExecutionException(
                "event loop rejected factory-time renderer failure"
        );
        IllegalArgumentException closeFailure = new IllegalArgumentException("close failed");
        UnsupportedOperationException terminationFailure =
                new UnsupportedOperationException("renderer termination failed");
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        AtomicReference<AudioPipeline> pipelineReference = new AtomicReference<>();
        AtomicReference<Throwable> listenerEscape = new AtomicReference<>();
        SessionManager manager = new SessionManager((sessionId, pipeline, failureListener) -> {
            pipelineReference.set(pipeline);
            renderer.observe(pipeline);
            renderer.attachFailureListener(failureListener);
            try {
                failureListener.accept(rendererFailure);
            } catch(Throwable escaped) {
                listenerEscape.set(escaped);
            }
            return renderer;
        });
        ControllableCloseChannel boundary = new ControllableCloseChannel();
        boundary.rejectExecuteWith(schedulingFailure);

        try {
            SessionException openFailure = assertThrows(
                    SessionException.class,
                    () -> manager.open(boundary.channel())
            );

            assertSame(rendererFailure, openFailure.getCause());
            assertNull(listenerEscape.get());
            assertEquals(0, manager.size());
            assertEquals(1, renderer.stopCount());
            assertFalse(pipelineReference.get().metrics().running());
            assertEquals(1, boundary.closeCount());

            CompletableFuture<Void> close = manager.closeAll();
            assertFalse(close.isDone());
            renderer.failTermination(terminationFailure);
            assertFalse(close.isDone());
            boundary.failClose(closeFailure);
            boundary.runPendingTasks();

            CompletionException aggregate = assertThrows(CompletionException.class, close::join);
            assertSame(rendererFailure, aggregate.getCause());
            assertEquals(
                    List.of(closeFailure, terminationFailure),
                    List.of(rendererFailure.getSuppressed())
            );
        } finally {
            boundary.allowExecute();
            renderer.completeTermination();
            boundary.failClose(closeFailure);
            boundary.runPendingTasks();
            CompletableFuture<Void> cleanup = manager.closeAll();
            boundary.runPendingTasks();
            cleanup.handle((ignored, failure) -> null).join();
            boundary.finishAndReleaseAll();
        }
    }

    @Test
    void closeAllLoserRecordsSchedulingFailureBeforeInactiveOwnerCanComplete() {
        RejectedExecutionException schedulingFailure = new RejectedExecutionException(
                "event loop rejected close after inactive won"
        );
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        renderer.completeTermination();
        SessionManager manager = new SessionManager(factory(renderer));
        ControllableCloseChannel boundary = new ControllableCloseChannel();
        AudioSession session = manager.open(boundary.channel());
        boundary.rejectExecuteWith(
                schedulingFailure,
                () -> manager.channelInactive(boundary.channel().id())
        );

        try {
            CompletableFuture<Void> close = manager.closeAll();
            CompletionException aggregate = assertThrows(CompletionException.class, close::join);

            assertSame(schedulingFailure, aggregate.getCause());
            assertEquals(0, schedulingFailure.getSuppressed().length);
            assertEquals(SessionState.CLOSED, session.state());
            assertEquals(0, manager.size());
            assertEquals(0, boundary.closeCount());
        } finally {
            boundary.allowExecute();
            manager.closeAll().handle((ignored, failure) -> null).join();
            boundary.finishAndReleaseAll();
        }
    }

    @Test
    void rejectedRendererFailureLoserJoinsCloseOwnerBeforeBoundariesComplete() {
        IllegalStateException rendererFailure = new IllegalStateException("render loop failed");
        RejectedExecutionException schedulingFailure = new RejectedExecutionException(
                "event loop rejected renderer failure after close won"
        );
        IllegalArgumentException closeFailure = new IllegalArgumentException("close failed");
        UnsupportedOperationException terminationFailure =
                new UnsupportedOperationException("renderer termination failed");
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        ControllableCloseChannel boundary = new ControllableCloseChannel();
        AudioSession session = manager.open(boundary.channel());
        acceptHandshake(manager, boundary.channel());
        CompletableFuture<Void> close = manager.closeAll();
        boundary.runPendingTasks();
        assertEquals(1, boundary.closeCount());
        assertEquals(0, manager.size());
        boundary.rejectExecuteWith(
                schedulingFailure,
                () -> renderer.failTermination(terminationFailure)
        );

        try {
            assertDoesNotThrow(() -> renderer.reportFailure(rendererFailure));
            boundary.failClose(closeFailure);
            boundary.runPendingTasks();
            CompletionException aggregate = assertThrows(CompletionException.class, close::join);

            assertSame(rendererFailure, aggregate.getCause());
            assertEquals(
                    List.of(schedulingFailure, closeFailure, terminationFailure),
                    List.of(rendererFailure.getSuppressed())
            );
            assertEquals(SessionState.FAILED, session.state());
            assertEquals(1, session.metrics().pipelineErrorCount());
            assertFalse(session.pipeline().metrics().running());
            assertEquals(1, boundary.closeCount());
        } finally {
            boundary.allowExecute();
            renderer.completeTermination();
            boundary.failClose(closeFailure);
            boundary.runPendingTasks();
            manager.closeAll().handle((ignored, failure) -> null).join();
            boundary.finishAndReleaseAll();
        }
    }

    @Test
    void acceptedRendererFailureQueuedBehindInactiveOwnerStillFailsSharedShutdown() {
        IllegalStateException rendererFailure = new IllegalStateException("render loop failed");
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        ControllableCloseChannel boundary = new ControllableCloseChannel();
        AudioSession session = manager.open(boundary.channel());

        renderer.reportFailure(rendererFailure);
        manager.channelInactive(boundary.channel().id());
        CompletableFuture<Void> close = manager.closeAll();
        renderer.completeTermination();
        assertFalse(close.isDone());
        boundary.runPendingTasks();

        CompletionException aggregate = assertThrows(CompletionException.class, close::join);
        assertSame(rendererFailure, aggregate.getCause());
        assertEquals(0, rendererFailure.getSuppressed().length);
        assertEquals(SessionState.CLOSED, session.state());
        assertEquals(0, manager.size());
        assertEquals(0, boundary.closeCount());
        boundary.finishAndReleaseAll();
    }

    @Test
    void acceptedRendererFailureOwnsCleanupAndAggregatesEveryBoundaryFailure() {
        IllegalStateException rendererFailure = new IllegalStateException("render loop failed");
        UnsupportedOperationException stopFailure = new UnsupportedOperationException(
                "renderer stop failed"
        );
        IllegalArgumentException closeFailure = new IllegalArgumentException("close failed");
        IllegalStateException terminationFailure = new IllegalStateException(
                "renderer termination failed"
        );
        ControllableAudioRenderer renderer = new ControllableAudioRenderer()
                .failStopWith(stopFailure);
        SessionManager manager = new SessionManager(factory(renderer));
        ControllableCloseChannel boundary = new ControllableCloseChannel();
        AudioSession session = manager.open(boundary.channel());
        acceptHandshake(manager, boundary.channel());

        renderer.reportFailure(rendererFailure);
        assertDoesNotThrow(boundary::runPendingTasks);

        try {
            assertEquals(SessionState.FAILED, session.state());
            assertEquals(1, session.metrics().pipelineErrorCount());
            assertFalse(session.pipeline().metrics().running());
            assertEquals(0, manager.size());
            assertEquals(1, boundary.closeCount());

            CompletableFuture<Void> close = manager.closeAll();
            assertFalse(close.isDone());
            renderer.failTermination(terminationFailure);
            assertFalse(close.isDone());
            boundary.failClose(closeFailure);
            boundary.runPendingTasks();

            CompletionException aggregate = assertThrows(CompletionException.class, close::join);
            assertSame(rendererFailure, aggregate.getCause());
            assertEquals(
                    List.of(stopFailure, closeFailure, terminationFailure),
                    List.of(rendererFailure.getSuppressed())
            );
            assertEquals(1, boundary.closeCount());
        } finally {
            renderer.completeTermination();
            boundary.failClose(closeFailure);
            boundary.runPendingTasks();
            CompletableFuture<Void> cleanup = manager.closeAll();
            boundary.runPendingTasks();
            cleanup.handle((ignored, failure) -> null).join();
            boundary.finishAndReleaseAll();
        }
    }

    @Test
    void repeatedRendererCauseIsPromotedAboveEarlierShutdownFailures() {
        IllegalStateException sharedFailure = new IllegalStateException(
                "channel and renderer failed"
        );
        UnsupportedOperationException stopFailure = new UnsupportedOperationException(
                "renderer stop failed"
        );
        IllegalArgumentException terminationFailure = new IllegalArgumentException(
                "renderer termination failed"
        );
        ControllableAudioRenderer renderer = new ControllableAudioRenderer()
                .failStopWith(stopFailure);
        SessionManager manager = new SessionManager(factory(renderer));
        ControllableCloseChannel boundary = new ControllableCloseChannel();
        manager.open(boundary.channel());

        CompletableFuture<Void> close = manager.closeAll();
        boundary.runPendingTasks();
        boundary.failClose(sharedFailure);
        boundary.runPendingTasks();
        renderer.reportFailure(sharedFailure);
        renderer.failTermination(terminationFailure);
        assertFalse(close.isDone());
        boundary.runPendingTasks();

        CompletionException aggregate = assertThrows(CompletionException.class, close::join);
        assertSame(sharedFailure, aggregate.getCause());
        assertEquals(
                List.of(stopFailure, terminationFailure),
                List.of(sharedFailure.getSuppressed())
        );
        assertEquals(1, boundary.closeCount());
        boundary.finishAndReleaseAll();
    }

    @Test
    void shutdownAggregationDoesNotSuppressFailureThatPointsBackToPrimary() {
        IllegalStateException rendererFailure = new IllegalStateException("render loop failed");
        IllegalStateException stopFailure = new IllegalStateException(
                "renderer stop failed",
                rendererFailure
        );
        ControllableAudioRenderer renderer = new ControllableAudioRenderer()
                .failStopWith(stopFailure);
        SessionManager manager = new SessionManager(factory(renderer));
        EmbeddedChannel channel = new EmbeddedChannel();
        manager.open(channel);
        acceptHandshake(manager, channel);

        renderer.reportFailure(rendererFailure);
        channel.runPendingTasks();
        CompletableFuture<Void> close = manager.closeAll();
        assertFalse(close.isDone());
        renderer.completeTermination();
        CompletionException aggregate = assertThrows(
                CompletionException.class,
                close::join
        );

        assertSame(rendererFailure, aggregate.getCause());
        assertEquals(0, rendererFailure.getSuppressed().length);
        channel.finishAndReleaseAll();
    }

    @Test
    void multipleSessionsTerminateIndependentlyBeforeCloseAllCompletes() {
        ControllableAudioRenderer firstRenderer = new ControllableAudioRenderer();
        ControllableAudioRenderer secondRenderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(firstRenderer, secondRenderer));
        EmbeddedChannel first = new EmbeddedChannel(DefaultChannelId.newInstance());
        EmbeddedChannel second = new EmbeddedChannel(DefaultChannelId.newInstance());
        AudioSession firstSession = manager.open(first);
        AudioSession secondSession = manager.open(second);
        acceptHandshake(manager, first);
        acceptHandshake(manager, second);

        CompletableFuture<Void> firstClose = manager.closeAll();
        first.runPendingTasks();
        second.runPendingTasks();

        assertFalse(firstClose.isDone());
        firstRenderer.completeTermination();
        assertFalse(firstClose.isDone());
        secondRenderer.completeTermination();
        firstClose.join();
        manager.closeAll().join();

        assertEquals(0, manager.size());
        assertFalse(first.isOpen());
        assertFalse(second.isOpen());
        assertEquals(SessionState.CLOSED, firstSession.state());
        assertEquals(SessionState.CLOSED, secondSession.state());
        first.finishAndReleaseAll();
        second.finishAndReleaseAll();
    }

    @Test
    void closeAllRunsAfterAlreadyQueuedSessionEventsAndEndsAsANormalClose() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        EmbeddedChannel channel = new EmbeddedChannel();
        AudioSession session = manager.open(channel);
        acceptHandshake(manager, channel);

        channel.eventLoop().execute(() -> manager.route(channel.id(), audio()));
        CompletableFuture<Void> close = manager.closeAll();
        channel.runPendingTasks();
        assertFalse(close.isDone());
        renderer.completeTermination();
        close.join();

        assertEquals(SessionState.CLOSED, session.state());
        assertEquals(1, session.metrics().audioPacketCount());
        assertEquals(0, session.metrics().protocolErrorCount());
        assertEquals(0, session.metrics().pipelineErrorCount());
        assertEquals(0, manager.size());
        channel.finishAndReleaseAll();
    }

    @Test
    void naturalChannelInactivityKeepsRendererTerminationVisibleToCloseAll() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        EmbeddedChannel channel = new EmbeddedChannel();
        AudioSession session = manager.open(channel);
        acceptHandshake(manager, channel);

        manager.channelInactive(channel.id());
        CompletableFuture<Void> close = manager.closeAll();

        assertEquals(SessionState.CLOSED, session.state());
        assertEquals(0, manager.size());
        assertEquals(1, renderer.stopCount());
        assertFalse(close.isDone());

        renderer.completeTermination();
        close.join();
        channel.finishAndReleaseAll();
    }

    @Test
    void rendererBackgroundFailureIsPostedToEventLoopBeforeFailingAndClosingChannel() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        EmbeddedChannel channel = new EmbeddedChannel(new AudioChannelHandler(manager));
        AudioSession session = manager.find(channel.id()).orElseThrow();
        channel.writeInbound(handshake());

        renderer.reportFailure(new IllegalStateException("render loop failed"));

        assertTrue(channel.isOpen());
        assertEquals(SessionState.READY, session.state());

        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertEquals(SessionState.FAILED, session.state());
        assertEquals(1, session.metrics().pipelineErrorCount());
        assertEquals(0, manager.size());
        renderer.completeTermination();
        manager.closeAll().join();
        channel.finishAndReleaseAll();
    }

    @Test
    void synchronousFactoryFailurePreventsOpenBeforeAcceptedEventLoopTask() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        IllegalStateException rendererFailure =
                new IllegalStateException("factory-time renderer failure");
        IllegalArgumentException closeFailure = new IllegalArgumentException("close failed");
        UnsupportedOperationException terminationFailure =
                new UnsupportedOperationException("renderer termination failed");
        AtomicReference<AudioPipeline> pipelineReference = new AtomicReference<>();
        AtomicReference<Throwable> listenerEscape = new AtomicReference<>();
        SessionManager manager = new SessionManager((sessionId, pipeline, failureListener) -> {
            pipelineReference.set(pipeline);
            renderer.observe(pipeline);
            renderer.attachFailureListener(failureListener);
            try {
                failureListener.accept(rendererFailure);
            } catch(Throwable escaped) {
                listenerEscape.set(escaped);
            }
            return renderer;
        });
        ControllableCloseChannel boundary = new ControllableCloseChannel();

        try {
            SessionException openFailure = assertThrows(
                    SessionException.class,
                    () -> manager.open(boundary.channel())
            );
            assertSame(rendererFailure, openFailure.getCause());
            assertNull(listenerEscape.get());
            assertEquals(0, manager.size());
            assertEquals(1, renderer.stopCount());
            assertFalse(pipelineReference.get().metrics().running());
            assertEquals(1, boundary.closeCount());

            CompletableFuture<Void> close = manager.closeAll();
            assertFalse(close.isDone());
            renderer.failTermination(terminationFailure);
            assertFalse(close.isDone());
            boundary.failClose(closeFailure);
            boundary.runPendingTasks();
            CompletionException aggregate = assertThrows(CompletionException.class, close::join);
            assertSame(rendererFailure, aggregate.getCause());
            assertEquals(
                    List.of(closeFailure, terminationFailure),
                    List.of(rendererFailure.getSuppressed())
            );
        } finally {
            renderer.completeTermination();
            boundary.failClose(closeFailure);
            boundary.runPendingTasks();
            CompletableFuture<Void> cleanup = manager.closeAll();
            boundary.runPendingTasks();
            cleanup.handle((ignored, failure) -> null).join();
            boundary.finishAndReleaseAll();
        }
    }

    @Test
    void nullSynchronousFactoryFailureIsNormalizedBeforePublication() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        AtomicReference<AudioPipeline> pipelineReference = new AtomicReference<>();
        AtomicReference<Throwable> listenerEscape = new AtomicReference<>();
        SessionManager manager = new SessionManager((sessionId, pipeline, failureListener) -> {
            pipelineReference.set(pipeline);
            renderer.observe(pipeline);
            renderer.attachFailureListener(failureListener);
            try {
                failureListener.accept(null);
            } catch(Throwable escaped) {
                listenerEscape.set(escaped);
            }
            return renderer;
        });
        EmbeddedChannel channel = new EmbeddedChannel();

        try {
            SessionException openFailure = assertThrows(
                    SessionException.class,
                    () -> manager.open(channel)
            );
            assertEquals("Unknown audio renderer failure", openFailure.getCause().getMessage());
            assertNull(listenerEscape.get());
            assertEquals(0, manager.size());
            assertTrue(renderer.stopCount() >= 1);
            assertFalse(pipelineReference.get().metrics().running());
            assertFalse(channel.isOpen());

            CompletableFuture<Void> close = manager.closeAll();
            assertFalse(close.isDone());
            renderer.completeTermination();
            CompletionException aggregate = assertThrows(CompletionException.class, close::join);
            assertSame(openFailure.getCause(), aggregate.getCause());
        } finally {
            renderer.completeTermination();
            CompletableFuture<Void> cleanup = manager.closeAll();
            channel.runPendingTasks();
            cleanup.handle((ignored, failure) -> null).join();
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void closeAllPreservesStopCloseAndRendererFailuresAndWaitsForDelayedClose() {
        IllegalStateException stopFailure = new IllegalStateException("stop failed");
        IllegalArgumentException closeFailure = new IllegalArgumentException("close failed");
        UnsupportedOperationException rendererFailure =
                new UnsupportedOperationException("renderer termination failed");
        ControllableAudioRenderer renderer = new ControllableAudioRenderer()
                .failStopWith(stopFailure);
        SessionManager manager = new SessionManager(factory(renderer));
        ControllableCloseChannel boundary = new ControllableCloseChannel();
        AudioSession session = manager.open(boundary.channel());

        CompletableFuture<Void> close = manager.closeAll();
        boundary.runPendingTasks();
        assertEquals(1, boundary.closeCount());
        assertFalse(close.isDone());

        renderer.failTermination(rendererFailure);
        assertFalse(close.isDone());

        boundary.failClose(closeFailure);
        boundary.runPendingTasks();
        CompletionException aggregate = assertThrows(CompletionException.class, close::join);

        assertSame(stopFailure, aggregate.getCause());
        assertEquals(
                List.of(closeFailure, rendererFailure),
                List.of(stopFailure.getSuppressed())
        );
        assertEquals(SessionState.CLOSED, session.state());
        boundary.finishAndReleaseAll();
    }

    @Test
    void lateFailureFromRemovedSessionCannotFailReplacementOnSameChannelId() {
        ControllableAudioRenderer removedRenderer = new ControllableAudioRenderer();
        ControllableAudioRenderer replacementRenderer = new ControllableAudioRenderer();
        IllegalStateException lateFailure = new IllegalStateException(
                "late renderer failure"
        );
        SessionManager manager = new SessionManager(factory(removedRenderer, replacementRenderer));
        EmbeddedChannel channel = new EmbeddedChannel();
        AudioSession removed = manager.open(channel);
        acceptHandshake(manager, channel);
        manager.channelInactive(channel.id());

        AudioSession replacement = manager.open(channel);
        acceptHandshake(manager, channel);
        removedRenderer.reportFailure(lateFailure);
        channel.runPendingTasks();

        assertEquals(SessionState.CLOSED, removed.state());
        assertEquals(SessionState.READY, replacement.state());
        assertTrue(channel.isOpen());

        CompletableFuture<Void> close = manager.closeAll();
        channel.runPendingTasks();
        removedRenderer.completeTermination();
        replacementRenderer.completeTermination();
        CompletionException aggregate = assertThrows(CompletionException.class, close::join);
        assertSame(lateFailure, aggregate.getCause());
        channel.finishAndReleaseAll();
    }

    @Test
    void rejectedDuplicatePublicationCannotLeaveUnownedShutdownParticipant() {
        ControllableAudioRenderer existingRenderer = new ControllableAudioRenderer();
        ControllableAudioRenderer rejectedRenderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(
                existingRenderer,
                rejectedRenderer
        ));
        EmbeddedChannel channel = new EmbeddedChannel();
        manager.open(channel);
        assertThrows(IllegalStateException.class, () -> manager.open(channel));

        rejectedRenderer.reportFailure(new IllegalStateException("late duplicate failure"));
        channel.runPendingTasks();
        CompletableFuture<Void> close = manager.closeAll();
        channel.runPendingTasks();
        existingRenderer.completeTermination();

        assertTrue(close.isDone());
        close.join();
        rejectedRenderer.completeTermination();
        channel.finishAndReleaseAll();
    }

    @Test
    void abortRemovesSessionStopsComponentsAndObservesFailedClose() {
        ControllableAudioRenderer renderer = new ControllableAudioRenderer();
        SessionManager manager = new SessionManager(factory(renderer));
        ControllableCloseChannel boundary = new ControllableCloseChannel();
        AudioSession session = manager.open(boundary.channel());
        IllegalStateException abortFailure = new IllegalStateException("event loop rejected work");
        IllegalArgumentException closeFailure = new IllegalArgumentException("close failed");

        manager.abort(boundary.channel().id(), abortFailure);
        CompletableFuture<Void> shutdown = manager.closeAll();

        assertAll(
                () -> assertEquals(SessionState.FAILED, session.state()),
                () -> assertEquals(0, manager.size()),
                () -> assertEquals(1, renderer.stopCount()),
                () -> assertEquals(1, boundary.closeCount()),
                () -> assertFalse(shutdown.isDone())
        );

        renderer.completeTermination();
        assertFalse(shutdown.isDone());
        boundary.failClose(closeFailure);

        CompletionException completion = assertThrows(
                CompletionException.class,
                shutdown::join
        );
        Throwable aggregate = completion.getCause();
        assertTrue(
                aggregate == closeFailure
                        || List.of(aggregate.getSuppressed()).contains(closeFailure)
        );
        boundary.finishAndReleaseAll();
    }

    @Test
    void rendererFactoryFailureDoesNotPublishPartialSession() {
        SessionManager manager = new SessionManager((sessionId, pipeline, listener) -> {
            throw new IllegalStateException("factory failed");
        });
        EmbeddedChannel channel = new EmbeddedChannel();

        assertThrows(IllegalStateException.class, () -> manager.open(channel));
        assertEquals(0, manager.size());

        channel.finishAndReleaseAll();
    }

    @Test
    void missingChannelIdCannotReceivePackets() {
        SessionManager manager = new SessionManager((sessionId, pipeline, listener) -> {
            throw new AssertionError("Missing-channel routing must not create a renderer");
        });
        EmbeddedChannel channel = new EmbeddedChannel();

        SessionException error = org.junit.jupiter.api.Assertions.assertThrows(
                SessionException.class,
                () -> manager.route(channel.id(), handshake())
        );

        assertTrue(error.getMessage().contains("No active session"));
        channel.finishAndReleaseAll();
    }

    private static HandshakePacket handshake() {
        return new HandshakePacket(1, 2, 48000, (byte) 2, (byte) 16);
    }

    private static AudioPacket audio() {
        return new AudioPacket(3, 4, 48000, (byte) 2, (short) 20, new byte[3_840]);
    }

    private static HandshakeDecision acceptHandshake(
            SessionManager manager,
            Channel channel
    ) {
        PendingHandshake pending = manager.route(channel.id(), handshake()).pendingHandshake();
        return manager.completeHandshake(channel.id(), pending.requestSequence(), null)
                .orElseThrow();
    }

    private static AudioRendererFactory factory(ControllableAudioRenderer... renderers) {
        Queue<ControllableAudioRenderer> remaining =
                new ConcurrentLinkedQueue<>(Arrays.asList(renderers));
        return (sessionId, pipeline, failureListener) -> {
            ControllableAudioRenderer renderer = remaining.remove();
            renderer.observe(pipeline);
            renderer.attachFailureListener(failureListener);
            renderer.completeStart();
            return renderer;
        };
    }

    private static void awaitFactoryRelease(CountDownLatch releaseFactory) {
        try {
            releaseFactory.await();
        } catch(InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while factory was gated", interrupted);
        }
    }

    private static final class ControllableCloseChannel {
        private final EmbeddedChannel delegate = new EmbeddedChannel();
        private final AtomicInteger closeCount = new AtomicInteger();
        private final AtomicReference<DefaultChannelPromise> closeFutureReference =
                new AtomicReference<>();
        private final AtomicReference<RuntimeException> executeFailure = new AtomicReference<>();
        private final AtomicReference<Runnable> executeFailureHook = new AtomicReference<>();
        private final EventLoop eventLoop = (EventLoop) Proxy.newProxyInstance(
                EventLoop.class.getClassLoader(),
                new Class<?>[] {EventLoop.class},
                (proxy, method, arguments) -> {
                    if(method.getName().equals("execute")) {
                        RuntimeException failure = executeFailure.get();
                        if(failure != null) {
                            Runnable hook = executeFailureHook.getAndSet(null);
                            if(hook != null) {
                                hook.run();
                            }
                            throw failure;
                        }
                    }
                    try {
                        return method.invoke(delegate.eventLoop(), arguments);
                    } catch(InvocationTargetException invocationFailure) {
                        throw invocationFailure.getCause();
                    }
                }
        );
        private final Channel channel = (Channel) Proxy.newProxyInstance(
                Channel.class.getClassLoader(),
                new Class<?>[] {Channel.class},
                (proxy, method, arguments) -> {
                    if(method.getName().equals("close") && method.getParameterCount() == 0) {
                        closeCount.incrementAndGet();
                        return closeFutureReference.get();
                    }
                    if(method.getName().equals("eventLoop")) {
                        return eventLoop;
                    }
                    try {
                        return method.invoke(delegate, arguments);
                    } catch(InvocationTargetException invocationFailure) {
                        throw invocationFailure.getCause();
                    }
                }
        );
        private final DefaultChannelPromise closeFuture;

        private ControllableCloseChannel() {
            closeFuture = new DefaultChannelPromise(channel, delegate.eventLoop());
            closeFutureReference.set(closeFuture);
        }

        private Channel channel() {
            return channel;
        }

        private int closeCount() {
            return closeCount.get();
        }

        private void rejectExecuteWith(RuntimeException failure) {
            rejectExecuteWith(failure, null);
        }

        private void rejectExecuteWith(RuntimeException failure, Runnable hook) {
            executeFailure.set(failure);
            executeFailureHook.set(hook);
        }

        private void allowExecute() {
            executeFailure.set(null);
            executeFailureHook.set(null);
        }

        private void failClose(Throwable failure) {
            closeFuture.tryFailure(failure);
        }

        private void runPendingTasks() {
            delegate.runPendingTasks();
        }

        private void finishAndReleaseAll() {
            delegate.finishAndReleaseAll();
        }
    }
}
