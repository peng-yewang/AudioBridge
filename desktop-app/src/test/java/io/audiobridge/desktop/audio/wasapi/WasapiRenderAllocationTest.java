package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Callback;
import com.sun.jna.CallbackReference;
import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;
import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.desktop.audio.pipeline.AudioPipeline;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WasapiRenderAllocationTest {
    private static final int BUFFER_FRAMES = 480;
    private static final int WARMUP_CYCLES = 20_000;
    private static final int MEASURED_CYCLES = 40_000;
    private static final long MAX_PROJECT_ALLOCATED_BYTES_PER_CYCLE = 8L;
    private static final long FIXED_MEASUREMENT_TOLERANCE_BYTES = 64L * 1024L;
    private static final long MAX_JNA_PUBLIC_API_RESIDUAL_BYTES_PER_CYCLE = 128L;
    private static final long MAX_CACHED_WAIT_BYTES_PER_CYCLE = 64L;
    private static final long MIN_PROXY_WAIT_OVERHEAD_BYTES_PER_CYCLE = 256L;
    private static final MethodHandle RAW_JNA_INVOKE_INT = rawJnaInvokeInt();

    @Test
    void jnaDeviceCallPathHasBoundedRendererThreadAllocationAfterWarmup() throws Exception {
        Assumptions.assumeTrue(
                Platform.isWindows(),
                "WASAPI allocation measurement requires Windows kernel events"
        );
        com.sun.management.ThreadMXBean allocationBean = allocationBean();
        AllocationMeasuringFactory streamFactory = new AllocationMeasuringFactory(allocationBean);
        AudioPipeline pipeline = new AudioPipeline(
                PcmAudioFormat.DESKTOP_PCM,
                PcmAudioFormat.DESKTOP_PCM.frameSizeBytes() * BUFFER_FRAMES
        );
        pipeline.start();
        AtomicReference<Throwable> runtimeFailure = new AtomicReference<>();
        WasapiAudioRenderer renderer = new WasapiAudioRenderer(
                "allocation-measurement",
                pipeline,
                new WasapiRendererConfig(BUFFER_FRAMES, BUFFER_FRAMES, true),
                streamFactory,
                runtimeFailure::set
        );

        renderer.start().get(10, TimeUnit.SECONDS);
        renderer.termination().get(20, TimeUnit.SECONDS);

        long allocatedBytes = streamFactory.measuredAllocatedBytes();
        long callbackBaselineBytes = streamFactory.callbackBaselineAllocatedBytes();
        long rawCallbackBaselineBytes = streamFactory.rawCallbackBaselineAllocatedBytes();
        long legacyWaitBytes = streamFactory.legacyWaitAllocatedBytes();
        long cachedWaitBytes = streamFactory.cachedWaitAllocatedBytes();
        long rawWaitBytes = streamFactory.rawWaitAllocatedBytes();
        long projectDeltaBytes = allocatedBytes - callbackBaselineBytes;
        long absoluteProjectDeltaBytes = Math.abs(projectDeltaBytes);
        long jnaPublicApiResidualBytes = callbackBaselineBytes - rawCallbackBaselineBytes;
        long publicComBytes = callbackBaselineBytes - cachedWaitBytes;
        long rawComBytes = rawCallbackBaselineBytes - rawWaitBytes;
        long comPublicApiResidualBytes = publicComBytes - rawComBytes;
        long waitPublicApiResidualBytes = cachedWaitBytes - rawWaitBytes;
        System.out.printf(
                "WASAPI allocation: full-event=%d B (%.3f B/cycle), "
                        + "public-JNA-full-baseline=%d B (%.3f B/cycle), "
                        + "raw-full-baseline=%d B (%.3f B/cycle), project-delta=%d B "
                        + "(%.3f B/cycle), JNA-public-residual=%d B (%.3f B/cycle); "
                        + "COM-pass public=%d B (%.3f B/cycle), raw=%d B "
                        + "(%.3f B/cycle), residual=%d B (%.3f B/cycle); "
                        + "wait legacy-proxy=%d B (%.3f B/cycle), cached-public=%d B "
                        + "(%.3f B/cycle), raw=%d B (%.3f B/cycle), residual=%d B "
                        + "(%.3f B/cycle)%n",
                allocatedBytes,
                perCycle(allocatedBytes),
                callbackBaselineBytes,
                perCycle(callbackBaselineBytes),
                rawCallbackBaselineBytes,
                perCycle(rawCallbackBaselineBytes),
                projectDeltaBytes,
                perCycle(projectDeltaBytes),
                jnaPublicApiResidualBytes,
                perCycle(jnaPublicApiResidualBytes),
                publicComBytes,
                perCycle(publicComBytes),
                rawComBytes,
                perCycle(rawComBytes),
                comPublicApiResidualBytes,
                perCycle(comPublicApiResidualBytes),
                legacyWaitBytes,
                perCycle(legacyWaitBytes),
                cachedWaitBytes,
                perCycle(cachedWaitBytes),
                rawWaitBytes,
                perCycle(rawWaitBytes),
                waitPublicApiResidualBytes,
                perCycle(waitPublicApiResidualBytes)
        );
        assertNull(runtimeFailure.get(), () -> "Unexpected renderer failure: " + runtimeFailure.get());
        assertEquals(MEASURED_CYCLES, streamFactory.measuredCycles());
        assertAllServiceCallsMeasured(streamFactory);
        assertTrue(
                absoluteProjectDeltaBytes
                        <= MAX_PROJECT_ALLOCATED_BYTES_PER_CYCLE * MEASURED_CYCLES
                        + FIXED_MEASUREMENT_TOLERANCE_BYTES,
                () -> "Renderer/JNA callback path allocated " + allocatedBytes
                        + " bytes; equivalent raw callbacks allocated " + callbackBaselineBytes
                        + " bytes; signed project delta was " + projectDeltaBytes
                        + " bytes across " + MEASURED_CYCLES + " cycles ("
                        + perCycle(projectDeltaBytes)
                        + " B/cycle)"
        );
        assertTrue(
                jnaPublicApiResidualBytes >= 0
                        && jnaPublicApiResidualBytes
                        <= MAX_JNA_PUBLIC_API_RESIDUAL_BYTES_PER_CYCLE * MEASURED_CYCLES,
                () -> "JNA public Function.invokeInt residual exceeded the measured bound: "
                        + jnaPublicApiResidualBytes + " bytes across " + MEASURED_CYCLES
                        + " cycles"
        );
        assertTrue(
                cachedWaitBytes <= MAX_CACHED_WAIT_BYTES_PER_CYCLE * MEASURED_CYCLES,
                () -> "Cached public-JNA wait exceeded its measured bound: "
                        + cachedWaitBytes + " bytes across " + MEASURED_CYCLES + " cycles"
        );
        assertTrue(
                legacyWaitBytes - cachedWaitBytes
                        >= MIN_PROXY_WAIT_OVERHEAD_BYTES_PER_CYCLE * MEASURED_CYCLES,
                () -> "Legacy Kernel32 proxy control did not expose the expected allocation: "
                        + legacyWaitBytes + " legacy bytes versus " + cachedWaitBytes
                        + " cached bytes"
        );
    }

    private static double perCycle(long bytes) {
        return (double) bytes / MEASURED_CYCLES;
    }

    private static void assertAllServiceCallsMeasured(AllocationMeasuringFactory streamFactory) {
        assertEquals(MEASURED_CYCLES, streamFactory.measuredWaitCalls());
        assertEquals(MEASURED_CYCLES, streamFactory.measuredPaddingCalls());
        assertEquals(MEASURED_CYCLES, streamFactory.measuredGetBufferCalls());
        assertEquals(MEASURED_CYCLES, streamFactory.measuredReleaseBufferCalls());
    }

    private static com.sun.management.ThreadMXBean allocationBean() {
        java.lang.management.ThreadMXBean platformBean = ManagementFactory.getThreadMXBean();
        Assumptions.assumeTrue(
                platformBean instanceof com.sun.management.ThreadMXBean,
                "Thread allocation accounting requires com.sun.management.ThreadMXBean"
        );
        com.sun.management.ThreadMXBean allocationBean =
                (com.sun.management.ThreadMXBean) platformBean;
        Assumptions.assumeTrue(
                allocationBean.isThreadAllocatedMemorySupported(),
                "Thread allocation accounting is not supported by this JVM"
        );
        if(!allocationBean.isThreadAllocatedMemoryEnabled()) {
            allocationBean.setThreadAllocatedMemoryEnabled(true);
        }
        return allocationBean;
    }

    private static final class AllocationMeasuringFactory implements WasapiStreamFactory {
        private final com.sun.management.ThreadMXBean allocationBean;
        private volatile long measuredAllocatedBytes = -1L;
        private volatile long callbackBaselineAllocatedBytes = -1L;
        private volatile long rawCallbackBaselineAllocatedBytes = -1L;
        private volatile long legacyWaitAllocatedBytes = -1L;
        private volatile long cachedWaitAllocatedBytes = -1L;
        private volatile long rawWaitAllocatedBytes = -1L;
        private volatile int measuredCycles;
        private volatile FakeComBoundary boundary;

        private AllocationMeasuringFactory(com.sun.management.ThreadMXBean allocationBean) {
            this.allocationBean = allocationBean;
        }

        @Override
        public WasapiStream open(PcmAudioFormat format, WasapiRendererConfig config) {
            NativeResourceStack resources = new NativeResourceStack();
            WinEvent renderEvent = resources.push(WinEvent.create(true));
            WinEvent stopEvent = resources.push(WinEvent.create(true));
            renderEvent.signal();
            FakeComBoundary boundary = new FakeComBoundary(
                    renderEvent.handle(),
                    stopEvent.handle()
            );
            this.boundary = boundary;
            JnaWasapiStream delegate = new JnaWasapiStream(
                    resources,
                    boundary.audioClient(),
                    boundary.renderClient(),
                    renderEvent,
                    stopEvent,
                    BUFFER_FRAMES,
                    BUFFER_FRAMES,
                    boundary::invokeWait
            );
            return new MeasuringStream(delegate, boundary, allocationBean, this);
        }

        private long measuredAllocatedBytes() {
            return measuredAllocatedBytes;
        }

        private long callbackBaselineAllocatedBytes() {
            return callbackBaselineAllocatedBytes;
        }

        private long rawCallbackBaselineAllocatedBytes() {
            return rawCallbackBaselineAllocatedBytes;
        }

        private long legacyWaitAllocatedBytes() {
            return legacyWaitAllocatedBytes;
        }

        private long cachedWaitAllocatedBytes() {
            return cachedWaitAllocatedBytes;
        }

        private long rawWaitAllocatedBytes() {
            return rawWaitAllocatedBytes;
        }

        private int measuredCycles() {
            return measuredCycles;
        }

        private int measuredWaitCalls() {
            return boundary.waitCalls();
        }

        private int measuredPaddingCalls() {
            return boundary.paddingCalls();
        }

        private int measuredGetBufferCalls() {
            return boundary.getBufferCalls();
        }

        private int measuredReleaseBufferCalls() {
            return boundary.releaseBufferCalls();
        }
    }

    private static final class MeasuringStream implements WasapiStream {
        private final JnaWasapiStream delegate;
        @SuppressWarnings("unused")
        private final FakeComBoundary boundary;
        private final com.sun.management.ThreadMXBean allocationBean;
        private final AllocationMeasuringFactory measurement;
        private int cycles;
        private long allocationStart;

        private MeasuringStream(
                JnaWasapiStream delegate,
                FakeComBoundary boundary,
                com.sun.management.ThreadMXBean allocationBean,
                AllocationMeasuringFactory measurement
        ) {
            this.delegate = delegate;
            this.boundary = boundary;
            this.allocationBean = allocationBean;
            this.measurement = measurement;
        }

        @Override
        public WasapiStreamInfo info() {
            return delegate.info();
        }

        @Override
        public void primeSilence() {
            delegate.primeSilence();
        }

        @Override
        public void start() {
            delegate.start();
            measurement.callbackBaselineAllocatedBytes = boundary.measureCallbackBaseline(
                    allocationBean
            );
            measurement.rawCallbackBaselineAllocatedBytes = boundary.measureRawCallbackBaseline(
                    allocationBean
            );
            measurement.legacyWaitAllocatedBytes = boundary.measureLegacyWait(allocationBean);
            measurement.cachedWaitAllocatedBytes = boundary.measureCachedWait(allocationBean);
            measurement.rawWaitAllocatedBytes = boundary.measureRawWait(allocationBean);
        }

        @Override
        public WasapiWaitResult awaitEvent() {
            if(cycles == WARMUP_CYCLES) {
                boundary.resetServiceCallCounts();
                allocationStart = currentThreadAllocatedBytes();
            } else if(cycles == WARMUP_CYCLES + MEASURED_CYCLES) {
                measurement.measuredAllocatedBytes =
                        currentThreadAllocatedBytes() - allocationStart;
                measurement.measuredCycles = MEASURED_CYCLES;
                return WasapiWaitResult.STOP_REQUESTED;
            }
            cycles++;
            return delegate.awaitEvent();
        }

        @Override
        public int writableFrames() {
            return delegate.writableFrames();
        }

        @Override
        public void write(byte[] pcm, int offset, int frames, boolean entirelySilent) {
            delegate.write(pcm, offset, frames, entirelySilent);
        }

        @Override
        public void stop() {
            delegate.stop();
        }

        @Override
        public void signalStop() {
        }

        @Override
        public void close() {
            delegate.close();
        }

        private long currentThreadAllocatedBytes() {
            return allocationBean.getThreadAllocatedBytes(Thread.currentThread().threadId());
        }
    }

    private static final class FakeComBoundary {
        private final Memory audioBuffer = new Memory(
                (long) BUFFER_FRAMES * PcmAudioFormat.DESKTOP_PCM.frameSizeBytes()
        );
        private final List<Callback> callbacks = new ArrayList<>();
        private final List<Memory> nativeMemory = new ArrayList<>();
        private final Memory audioClientObject;
        private final Memory renderClientObject;
        private final IntByReference baselinePadding = new IntByReference();
        private final PointerByReference baselineBuffer = new PointerByReference();
        private final ReusableNativePointer baselineBufferView = new ReusableNativePointer();
        private final Function paddingFunction;
        private final Function getBufferFunction;
        private final Function releaseBufferFunction;
        private final Object[] paddingArguments;
        private final Object[] getBufferArguments;
        private final Object[] releaseBufferArguments;
        private final Object[] rawPaddingArguments;
        private final Object[] rawGetBufferArguments;
        private final Object[] rawReleaseBufferArguments;
        private final WinNT.HANDLE[] waitHandles;
        private final Memory nativeWaitHandles;
        private final Function waitFunction;
        private final Object[] waitArguments;
        private int paddingCalls;
        private int getBufferCalls;
        private int releaseBufferCalls;
        private int waitCalls;

        private FakeComBoundary(WinNT.HANDLE renderHandle, WinNT.HANDLE stopHandle) {
            audioClientObject = comObject(12);
            renderClientObject = comObject(5);

            install(audioClientObject, AudioClient3.GET_CURRENT_PADDING_SLOT,
                    (CurrentPaddingCallback) (ignored, padding) -> {
                        paddingCalls++;
                        padding.setInt(0, 0);
                        return 0;
                    });
            install(audioClientObject, AudioClient3.START_SLOT,
                    (NoArgumentCallback) ignored -> 0);
            install(audioClientObject, AudioClient3.STOP_SLOT,
                    (NoArgumentCallback) ignored -> 0);
            install(renderClientObject, AudioRenderClient.GET_BUFFER_SLOT,
                    (GetBufferCallback) (ignored, frames, data) -> {
                        getBufferCalls++;
                        data.setPointer(0, audioBuffer);
                        return 0;
                    });
            install(renderClientObject, AudioRenderClient.RELEASE_BUFFER_SLOT,
                    (ReleaseBufferCallback) (ignored, frames, flags) -> {
                        releaseBufferCalls++;
                        return 0;
                    });

            paddingFunction = function(audioClientObject, AudioClient3.GET_CURRENT_PADDING_SLOT);
            getBufferFunction = function(renderClientObject, AudioRenderClient.GET_BUFFER_SLOT);
            releaseBufferFunction = function(renderClientObject, AudioRenderClient.RELEASE_BUFFER_SLOT);
            Integer frameArgument = BUFFER_FRAMES;
            paddingArguments = new Object[]{audioClientObject, baselinePadding.getPointer()};
            getBufferArguments = new Object[]{
                    renderClientObject,
                    frameArgument,
                    baselineBuffer.getPointer()
            };
            releaseBufferArguments = new Object[]{
                    renderClientObject,
                    frameArgument,
                    Integer.valueOf(WasapiConstants.AUDCLNT_BUFFERFLAGS_SILENT)
            };
            rawPaddingArguments = new Object[]{audioClientObject, baselinePadding.getPointer()};
            rawGetBufferArguments = new Object[]{
                    renderClientObject,
                    frameArgument,
                    baselineBuffer.getPointer()
            };
            rawReleaseBufferArguments = releaseBufferArguments;

            waitHandles = new WinNT.HANDLE[]{renderHandle, stopHandle};
            nativeWaitHandles = new Memory((long) waitHandles.length * Native.POINTER_SIZE);
            for(int index = 0; index < waitHandles.length; index++) {
                nativeWaitHandles.setPointer(
                        (long) index * Native.POINTER_SIZE,
                        waitHandles[index].getPointer()
                );
            }
            waitFunction = NativeLibrary.getInstance("kernel32").getFunction(
                    "WaitForMultipleObjects",
                    Function.ALT_CONVENTION
            );
            waitArguments = new Object[]{
                    Integer.valueOf(waitHandles.length),
                    nativeWaitHandles,
                    Integer.valueOf(0),
                    Integer.valueOf(WinBase.INFINITE)
            };
        }

        private AudioClient3 audioClient() {
            return new AudioClient3(audioClientObject);
        }

        private AudioRenderClient renderClient() {
            return new AudioRenderClient(renderClientObject, BUFFER_FRAMES);
        }

        private void resetServiceCallCounts() {
            waitCalls = 0;
            paddingCalls = 0;
            getBufferCalls = 0;
            releaseBufferCalls = 0;
        }

        private int paddingCalls() {
            return paddingCalls;
        }

        private int getBufferCalls() {
            return getBufferCalls;
        }

        private int releaseBufferCalls() {
            return releaseBufferCalls;
        }

        private int waitCalls() {
            return waitCalls;
        }

        private int invokeWait(Object[] arguments) {
            waitCalls++;
            return waitFunction.invokeInt(arguments);
        }

        private long measureCallbackBaseline(com.sun.management.ThreadMXBean allocationBean) {
            for(int index = 0; index < WARMUP_CYCLES; index++) {
                invokeCallbackCycle();
            }
            long start = allocationBean.getThreadAllocatedBytes(Thread.currentThread().threadId());
            for(int index = 0; index < MEASURED_CYCLES; index++) {
                invokeCallbackCycle();
            }
            return allocationBean.getThreadAllocatedBytes(Thread.currentThread().threadId()) - start;
        }

        private long measureRawCallbackBaseline(
                com.sun.management.ThreadMXBean allocationBean
        ) {
            for(int index = 0; index < WARMUP_CYCLES; index++) {
                invokeRawCallbackCycle();
            }
            long start = allocationBean.getThreadAllocatedBytes(Thread.currentThread().threadId());
            for(int index = 0; index < MEASURED_CYCLES; index++) {
                invokeRawCallbackCycle();
            }
            return allocationBean.getThreadAllocatedBytes(Thread.currentThread().threadId()) - start;
        }

        private long measureLegacyWait(com.sun.management.ThreadMXBean allocationBean) {
            return measureWait(allocationBean, this::invokeLegacyWait);
        }

        private long measureCachedWait(com.sun.management.ThreadMXBean allocationBean) {
            return measureWait(allocationBean, this::invokeCachedWait);
        }

        private long measureRawWait(com.sun.management.ThreadMXBean allocationBean) {
            return measureWait(allocationBean, this::invokeRawWait);
        }

        private long measureWait(
                com.sun.management.ThreadMXBean allocationBean,
                Runnable invocation
        ) {
            for(int index = 0; index < WARMUP_CYCLES; index++) {
                invocation.run();
            }
            long start = allocationBean.getThreadAllocatedBytes(Thread.currentThread().threadId());
            for(int index = 0; index < MEASURED_CYCLES; index++) {
                invocation.run();
            }
            return allocationBean.getThreadAllocatedBytes(Thread.currentThread().threadId()) - start;
        }

        private void invokeLegacyWait() {
            requireAudioWait(Kernel32.INSTANCE.WaitForMultipleObjects(
                    waitHandles.length,
                    waitHandles,
                    false,
                    WinBase.INFINITE
            ));
        }

        private void invokeCachedWait() {
            requireAudioWait(waitFunction.invokeInt(waitArguments));
        }

        private void invokeRawWait() {
            requireAudioWait(rawInvoke(waitFunction, waitArguments));
        }

        private static void requireAudioWait(int result) {
            if(result != WinBase.WAIT_OBJECT_0) {
                throw new IllegalStateException("Unexpected allocation-test wait result: " + result);
            }
        }

        private void invokeCallbackCycle() {
            invokeCachedWait();
            baselineBuffer.setValue(null);
            paddingFunction.invokeInt(paddingArguments);
            getBufferFunction.invokeInt(getBufferArguments);
            requireNativeBuffer();
            releaseBufferFunction.invokeInt(releaseBufferArguments);
        }

        private void invokeRawCallbackCycle() {
            invokeRawWait();
            baselineBuffer.setValue(null);
            rawInvoke(paddingFunction, rawPaddingArguments);
            rawInvoke(getBufferFunction, rawGetBufferArguments);
            requireNativeBuffer();
            rawInvoke(releaseBufferFunction, rawReleaseBufferArguments);
        }

        private void requireNativeBuffer() {
            baselineBufferView.readFrom(baselineBuffer);
            if(Pointer.nativeValue(baselineBufferView) == 0) {
                throw new IllegalStateException("Allocation-test callback returned a null buffer");
            }
        }

        private Memory comObject(int slotCount) {
            Memory vtable = new Memory((long) slotCount * Native.POINTER_SIZE);
            vtable.clear();
            Memory object = new Memory(Native.POINTER_SIZE);
            object.setPointer(0, vtable);
            nativeMemory.add(vtable);
            nativeMemory.add(object);
            return object;
        }

        private void install(Memory object, int slot, Callback callback) {
            callbacks.add(callback);
            Pointer vtable = object.getPointer(0);
            vtable.setPointer(
                    (long) slot * Native.POINTER_SIZE,
                    CallbackReference.getFunctionPointer(callback)
            );
        }

        private static Function function(Memory object, int slot) {
            return ComObject.vtableFunction(
                    object.getPointer(0).getPointer((long) slot * Native.POINTER_SIZE)
            );
        }
    }

    private interface CurrentPaddingCallback extends StdCallLibrary.StdCallCallback {
        int invoke(Pointer self, Pointer paddingFrames);
    }

    private interface NoArgumentCallback extends StdCallLibrary.StdCallCallback {
        int invoke(Pointer self);
    }

    private interface GetBufferCallback extends StdCallLibrary.StdCallCallback {
        int invoke(Pointer self, int frames, Pointer data);
    }

    private interface ReleaseBufferCallback extends StdCallLibrary.StdCallCallback {
        int invoke(Pointer self, int frames, int flags);
    }

    private static MethodHandle rawJnaInvokeInt() {
        try {
            return MethodHandles.privateLookupIn(Native.class, MethodHandles.lookup()).findStatic(
                    Native.class,
                    "invokeInt",
                    MethodType.methodType(
                            int.class,
                            Function.class,
                            long.class,
                            int.class,
                            Object[].class
                    )
            );
        } catch(ReflectiveOperationException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    private static int rawInvoke(Function function, Object[] arguments) {
        try {
            return (int) RAW_JNA_INVOKE_INT.invokeExact(
                    function,
                    Pointer.nativeValue(function),
                    function.getCallingConvention(),
                    arguments
            );
        } catch(RuntimeException | Error failure) {
            throw failure;
        } catch(Throwable failure) {
            throw new IllegalStateException("Raw JNA allocation baseline failed", failure);
        }
    }
}
