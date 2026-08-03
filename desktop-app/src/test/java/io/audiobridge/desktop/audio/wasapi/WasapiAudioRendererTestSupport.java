package io.audiobridge.desktop.audio.wasapi;

import io.audiobridge.desktop.audio.PcmAudioFormat;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class WasapiAudioRendererTestSupport {
    private static final long TIMEOUT_SECONDS = 5L;

    private WasapiAudioRendererTestSupport() {
    }

    enum Call {
        OPEN,
        INFO,
        PRIME,
        START,
        AWAIT,
        WRITABLE,
        WRITE,
        STOP,
        CLOSE
    }

    record WriteCall(
            byte[] pcm,
            int frames,
            boolean entirelySilent,
            ScratchIdentity scratch
    ) {
    }

    static final class ScratchIdentity {
        private final byte[] array;

        private ScratchIdentity(byte[] array) {
            this.array = array;
        }

        @Override
        public boolean equals(Object candidate) {
            return candidate instanceof ScratchIdentity other && array == other.array;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(array);
        }
    }

    static final class FakeWasapiStreamFactory implements WasapiStreamFactory {
        private final FakeWasapiStream stream;
        private final CountDownLatch openEntered = new CountDownLatch(1);
        private final AtomicReference<CountDownLatch> openGate = new AtomicReference<>();
        private final AtomicInteger openCount = new AtomicInteger();

        private volatile RuntimeException openFailure;
        private volatile Thread openThread;
        private volatile PcmAudioFormat openedFormat;
        private volatile WasapiRendererConfig openedConfig;

        FakeWasapiStreamFactory(FakeWasapiStream stream) {
            this.stream = Objects.requireNonNull(stream);
        }

        @Override
        public WasapiStream open(PcmAudioFormat format, WasapiRendererConfig config) {
            openCount.incrementAndGet();
            openThread = Thread.currentThread();
            openedFormat = format;
            openedConfig = config;
            openEntered.countDown();
            awaitGate(openGate.get(), "open");
            RuntimeException failure = openFailure;
            if(failure != null) {
                throw failure;
            }
            stream.bindOwner(openThread);
            stream.record(Call.OPEN);
            return stream;
        }

        void blockBeforeOpen() {
            openGate.set(new CountDownLatch(1));
        }

        void allowOpen() {
            CountDownLatch gate = openGate.get();
            if(gate != null) {
                gate.countDown();
            }
        }

        void awaitOpenEntered() throws InterruptedException {
            assertTrue(openEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }

        void failOpenWith(RuntimeException failure) {
            openFailure = Objects.requireNonNull(failure);
        }

        int openCount() {
            return openCount.get();
        }

        Thread openThread() {
            return openThread;
        }

        PcmAudioFormat openedFormat() {
            return openedFormat;
        }

        WasapiRendererConfig openedConfig() {
            return openedConfig;
        }
    }

    static final class FakeWasapiStream implements WasapiStream {
        private final WasapiStreamInfo info;
        private final List<Invocation> invocations = new CopyOnWriteArrayList<>();
        private final List<WriteCall> writes = new CopyOnWriteArrayList<>();
        private final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
        private final CountDownLatch startEntered = new CountDownLatch(1);
        private final CountDownLatch awaitEntered = new CountDownLatch(1);
        private final AtomicReference<CountDownLatch> startGate = new AtomicReference<>();
        private final AtomicReference<RuntimeException> nextWriteFailure = new AtomicReference<>();
        private final AtomicReference<RuntimeException> nextSignalStopFailure =
                new AtomicReference<>();
        private final AtomicInteger signalStopCount = new AtomicInteger();

        private volatile Thread owner;
        private volatile Event currentEvent;
        private volatile RuntimeException startFailure;
        private volatile RuntimeException stopFailure;
        private volatile RuntimeException closeFailure;
        private volatile boolean closed;
        private volatile boolean stopRequested;

        FakeWasapiStream(WasapiStreamInfo info) {
            this.info = Objects.requireNonNull(info);
        }

        @Override
        public WasapiStreamInfo info() {
            record(Call.INFO);
            return info;
        }

        @Override
        public void primeSilence() {
            record(Call.PRIME);
        }

        @Override
        public void start() {
            record(Call.START);
            startEntered.countDown();
            awaitGate(startGate.get(), "start");
            RuntimeException failure = startFailure;
            if(failure != null) {
                throw failure;
            }
        }

        @Override
        public WasapiWaitResult awaitEvent() {
            record(Call.AWAIT);
            awaitEntered.countDown();
            Event event = null;
            while(event == null) {
                try {
                    event = events.poll(100, TimeUnit.MILLISECONDS);
                } catch(InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(
                            "Strict fake await was unexpectedly interrupted",
                            interrupted
                    );
                }
                if(event == null && stopRequested) {
                    return WasapiWaitResult.STOP_REQUESTED;
                }
            }
            currentEvent = event;
            if(event.waitFailure() != null) {
                throw event.waitFailure();
            }
            return event.result();
        }

        @Override
        public int writableFrames() {
            record(Call.WRITABLE);
            Event event = currentEvent;
            if(event == null || event.result() != WasapiWaitResult.AUDIO_READY) {
                throw new AssertionError("writableFrames called without an audio-ready event");
            }
            if(event.writableFailure() != null) {
                throw event.writableFailure();
            }
            return event.writableFrames();
        }

        @Override
        public void write(byte[] pcm, int offset, int frames, boolean entirelySilent) {
            record(Call.WRITE);
            RuntimeException failure = nextWriteFailure.getAndSet(null);
            if(failure != null) {
                throw failure;
            }
            int length = Math.multiplyExact(frames, info.frameSizeBytes());
            writes.add(new WriteCall(
                    Arrays.copyOfRange(pcm, offset, offset + length),
                    frames,
                    entirelySilent,
                    new ScratchIdentity(pcm)
            ));
        }

        @Override
        public void stop() {
            record(Call.STOP);
            RuntimeException failure = stopFailure;
            if(failure != null) {
                throw failure;
            }
        }

        @Override
        public void signalStop() {
            if(closed) {
                throw new AssertionError("signalStop called after close");
            }
            signalStopCount.incrementAndGet();
            stopRequested = true;
            RuntimeException failure = nextSignalStopFailure.getAndSet(null);
            if(failure != null) {
                throw failure;
            }
            events.offer(Event.stop());
        }

        @Override
        public void close() {
            record(Call.CLOSE);
            closed = true;
            RuntimeException failure = closeFailure;
            if(failure != null) {
                throw failure;
            }
        }

        void bindOwner(Thread thread) {
            if(owner != null) {
                throw new AssertionError("Strict fake stream was opened more than once");
            }
            owner = Objects.requireNonNull(thread);
        }

        void record(Call call) {
            Thread current = Thread.currentThread();
            if(owner != current) {
                throw new AssertionError(
                        call + " ran outside the owner thread: owner=" + owner + ", current=" + current
                );
            }
            invocations.add(new Invocation(call, current));
        }

        void blockBeforeStart() {
            startGate.set(new CountDownLatch(1));
        }

        void allowStart() {
            CountDownLatch gate = startGate.get();
            if(gate != null) {
                gate.countDown();
            }
        }

        void awaitStartEntered() throws InterruptedException {
            assertTrue(startEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }

        void awaitAwaitEntered() throws InterruptedException {
            assertTrue(awaitEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }

        void audioReady(int writableFrames) {
            if(writableFrames < 0 || writableFrames > info.bufferFrames()) {
                throw new IllegalArgumentException("Invalid fake writable frames: " + writableFrames);
            }
            events.add(Event.audioReady(writableFrames));
        }

        void audioReadyThenFailWritable(RuntimeException failure) {
            events.add(Event.writableFailure(Objects.requireNonNull(failure)));
        }

        void requestStopEvent() {
            events.add(Event.stop());
        }

        void failNextWaitWith(RuntimeException failure) {
            events.add(Event.waitFailure(Objects.requireNonNull(failure)));
        }

        void failNextWriteWith(RuntimeException failure) {
            nextWriteFailure.set(Objects.requireNonNull(failure));
        }

        void failNextSignalStopWith(RuntimeException failure) {
            nextSignalStopFailure.set(Objects.requireNonNull(failure));
        }

        void failStartWith(RuntimeException failure) {
            startFailure = Objects.requireNonNull(failure);
        }

        void failStopWith(RuntimeException failure) {
            stopFailure = Objects.requireNonNull(failure);
        }

        void failCloseWith(RuntimeException failure) {
            closeFailure = Objects.requireNonNull(failure);
        }

        List<Call> calls() {
            return invocations.stream().map(Invocation::call).toList();
        }

        int callCount(Call call) {
            return (int) invocations.stream().filter(invocation -> invocation.call() == call).count();
        }

        int signalStopCount() {
            return signalStopCount.get();
        }

        List<WriteCall> writes() {
            return List.copyOf(writes);
        }

        WriteCall onlyWrite() {
            assertEquals(1, writes.size());
            return writes.getFirst();
        }

        int totalWrittenFrames() {
            return writes.stream().mapToInt(WriteCall::frames).sum();
        }

        boolean deviceCallsUseOnly(Thread thread) {
            Set<Thread> threads = invocations.stream()
                    .map(Invocation::thread)
                    .collect(java.util.stream.Collectors.toSet());
            return threads.equals(Set.of(thread));
        }
    }

    private record Invocation(Call call, Thread thread) {
    }

    private record Event(
            WasapiWaitResult result,
            int writableFrames,
            RuntimeException waitFailure,
            RuntimeException writableFailure
    ) {
        private static Event audioReady(int frames) {
            return new Event(WasapiWaitResult.AUDIO_READY, frames, null, null);
        }

        private static Event stop() {
            return new Event(WasapiWaitResult.STOP_REQUESTED, 0, null, null);
        }

        private static Event waitFailure(RuntimeException failure) {
            return new Event(WasapiWaitResult.AUDIO_READY, 0, failure, null);
        }

        private static Event writableFailure(RuntimeException failure) {
            return new Event(WasapiWaitResult.AUDIO_READY, 0, null, failure);
        }
    }

    static void awaitGate(CountDownLatch gate, String operation) {
        if(gate == null) {
            return;
        }
        try {
            if(!gate.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting to release fake " + operation);
            }
        } catch(InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting to release fake " + operation, interrupted);
        }
    }
}
