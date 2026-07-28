package io.audiobridge.desktop.audio.renderer;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParkingRenderWaitStrategyTest {

    @Test
    void preInterruptedCallerReturnsWithoutPollingTheClockAndPreservesInterrupt() {
        ParkingRenderWaitStrategy waitStrategy = new ParkingRenderWaitStrategy(1_000_000L);
        AtomicInteger clockReads = new AtomicInteger();
        AtomicBoolean interruptedAfterWait = new AtomicBoolean();

        assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
            Thread.currentThread().interrupt();
            try {
                waitStrategy.awaitUntil(
                        10L,
                        () -> clockReads.incrementAndGet() == 1 ? 0L : 10L,
                        () -> false
                );
                interruptedAfterWait.set(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
        });

        assertAll(
                () -> assertEquals(0, clockReads.get()),
                () -> assertTrue(interruptedAfterWait.get())
        );
    }
}
