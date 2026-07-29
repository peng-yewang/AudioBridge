package io.audiobridge.desktop.audio.wasapi;

import io.audiobridge.desktop.audio.PcmAudioFormat;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("windowsNative")
class JnaWasapiStreamIntegrationTest {
    private static final int HRESULT_NOT_FOUND = 0x8007_0490;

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

            ScheduledFuture<?> audioDeadline = watchdog.schedule(
                    stream::signalStop,
                    5,
                    TimeUnit.SECONDS
            );
            assertEquals(WasapiWaitResult.AUDIO_READY, stream.awaitEvent());
            audioDeadline.cancel(false);

            int writableFrames = stream.writableFrames();
            if(writableFrames > 0) {
                stream.write(new byte[info.bufferBytes()], 0, writableFrames, true);
            }

            watchdog.schedule(stream::signalStop, 20, TimeUnit.MILLISECONDS);
            assertEquals(WasapiWaitResult.STOP_REQUESTED, stream.awaitEvent());
            stream.stop();
        } finally {
            watchdog.shutdownNow();
        }
    }

}
