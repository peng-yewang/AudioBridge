package io.audiobridge.desktop.audio.wasapi;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import io.audiobridge.desktop.audio.pipeline.AudioPipeline;
import io.audiobridge.desktop.audio.renderer.RendererMetrics;
import io.audiobridge.protocol.message.AudioPacket;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("windowsNative")
class JnaWasapiStreamIntegrationTest {
    private static final int HRESULT_NOT_FOUND = 0x8007_0490;
    private static final int TONE_FRAMES = 12_000;
    private static final int TONE_AMPLITUDE = 1_000;

    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    void opensDefaultEndpointAndCompletesEventDrivenSilenceLifecycle() {
        Assumptions.assumeTrue(
                System.getProperty("os.name", "").startsWith("Windows"),
                "WASAPI integration requires Windows"
        );

        try {
            verifyLifecycle();
        } catch(WasapiException failure) {
            Assumptions.assumeFalse(
                    failure.operation().equals("IMMDeviceEnumerator.GetDefaultAudioEndpoint")
                            && failure.hresult() == HRESULT_NOT_FOUND,
                    "No default Windows render endpoint is available"
            );
            throw failure;
        }
    }

    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    void rendersPrecomputedStereoToneThroughPipelineWithOneRendererFillArray() throws Exception {
        Assumptions.assumeTrue(
                System.getProperty("os.name", "").startsWith("Windows"),
                "WASAPI integration requires Windows"
        );

        byte[] tone = stereoTone440Hz(TONE_FRAMES);
        AudioPipeline pipeline = new AudioPipeline(PcmAudioFormat.DESKTOP_PCM, tone.length);
        pipeline.start();
        pipeline.accept(new AudioPacket(
                1,
                2,
                48_000,
                (byte) 2,
                (short) 250,
                tone
        ));

        TrackingWasapiStreamFactory streams = new TrackingWasapiStreamFactory(
                new JnaWasapiStreamFactory(),
                tone
        );
        String sessionId = "native-tone-" + UUID.randomUUID();
        AtomicReference<Throwable> runtimeFailure = new AtomicReference<>();
        WasapiAudioRenderer renderer = new WasapiAudioRenderer(
                sessionId,
                pipeline,
                WasapiRendererConfig.stableDefault(),
                streams,
                runtimeFailure::set
        );
        ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor();

        try {
            awaitReadiness(renderer);
            watchdog.schedule(renderer::stop, 500, TimeUnit.MILLISECONDS);
            renderer.termination().get(10, TimeUnit.SECONDS);
            streams.awaitOwnerExit();

            RendererMetrics metrics = renderer.metrics();
            System.out.printf(
                    "WASAPI tone: periodFrames=%d, bufferFrames=%d, renderCycles=%d, "
                            + "readPcmBytes=%d, confirmedToneBytes=%d, delegatedWriteCycles=%d%n",
                    metrics.enginePeriodFrames(),
                    metrics.endpointBufferFrames(),
                    metrics.renderCycleCount(),
                    metrics.readPcmBytes(),
                    streams.confirmedToneBytes(),
                    streams.delegatedWriteCycles()
            );
            assertAll(
                    () -> assertTrue(metrics.enginePeriodFrames() > 0),
                    () -> assertTrue(metrics.endpointBufferFrames() > 0),
                    () -> assertTrue(metrics.renderCycleCount() > 0),
                    () -> assertTrue(metrics.readPcmBytes() > 0),
                    () -> assertEquals(tone.length, streams.confirmedToneBytes()),
                    () -> assertTrue(streams.confirmedNonZeroToneByte()),
                    () -> assertTrue(streams.delegatedWriteCycles() > 0),
                    () -> assertTrue(streams.reusedOneRendererFillArray()),
                    () -> assertNull(runtimeFailure.get()),
                    () -> assertNull(metrics.failureReason()),
                    () -> assertFalse(metrics.threadAlive()),
                    () -> assertFalse(threadAlive("audiobridge-wasapi-" + sessionId))
            );
        } finally {
            renderer.stop();
            renderer.termination().get(10, TimeUnit.SECONDS);
            streams.awaitOwnerExit();
            pipeline.stop();
            watchdog.shutdownNow();
        }
    }

    private static void verifyLifecycle() {
        ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor();
        try(WasapiStream stream = new JnaWasapiStreamFactory().open(
                PcmAudioFormat.DESKTOP_PCM,
                WasapiRendererConfig.stableDefault()
        )) {
            WasapiStreamInfo info = stream.info();
            System.out.printf(
                    "WASAPI endpoint: periodFrames=%d, bufferFrames=%d, frameSizeBytes=%d%n",
                    info.periodFrames(),
                    info.bufferFrames(),
                    info.frameSizeBytes()
            );
            assertTrue(info.bufferFrames() >= info.periodFrames());

            stream.primeSilence();
            stream.start();
            byte[] silence = new byte[info.bufferBytes()];

            ScheduledFuture<?> audioDeadline = watchdog.schedule(
                    stream::signalStop,
                    5,
                    TimeUnit.SECONDS
            );
            assertEquals(WasapiWaitResult.AUDIO_READY, stream.awaitEvent());
            audioDeadline.cancel(false);

            int writableFrames = stream.writableFrames();
            if(writableFrames > 0) {
                stream.write(silence, 0, writableFrames, true);
            }

            watchdog.schedule(stream::signalStop, 20, TimeUnit.MILLISECONDS);
            WasapiWaitResult result = null;
            for(int event = 0; event < 100 && result != WasapiWaitResult.STOP_REQUESTED; event++) {
                result = stream.awaitEvent();
                if(result == WasapiWaitResult.AUDIO_READY) {
                    writableFrames = stream.writableFrames();
                    if(writableFrames > 0) {
                        stream.write(silence, 0, writableFrames, true);
                    }
                }
            }
            assertEquals(WasapiWaitResult.STOP_REQUESTED, result);
            stream.stop();
        } finally {
            watchdog.shutdownNow();
        }
    }

    private static void awaitReadiness(WasapiAudioRenderer renderer) throws Exception {
        try {
            renderer.start().get(10, TimeUnit.SECONDS);
        } catch(ExecutionException failure) {
            Throwable cause = failure.getCause();
            if(cause instanceof RuntimeException runtimeFailure) {
                throw runtimeFailure;
            }
            if(cause instanceof Error error) {
                throw error;
            }
            throw failure;
        }
    }

    private static byte[] stereoTone440Hz(int frames) {
        byte[] tone = new byte[Math.multiplyExact(frames, 4)];
        for(int frame = 0; frame < frames; frame++) {
            short sample = (short) Math.round(
                    Math.sin(2.0 * Math.PI * 440.0 * frame / 48_000.0) * TONE_AMPLITUDE
            );
            int offset = frame * 4;
            tone[offset] = (byte) sample;
            tone[offset + 1] = (byte) (sample >>> 8);
            tone[offset + 2] = (byte) sample;
            tone[offset + 3] = (byte) (sample >>> 8);
        }
        return tone;
    }

    private static boolean threadAlive(String name) {
        return Thread.getAllStackTraces().keySet().stream()
                .anyMatch(thread -> thread.isAlive() && thread.getName().equals(name));
    }

}
