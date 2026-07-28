package io.audiobridge.desktop.audio.renderer;

import java.util.Objects;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

final class ParkingRenderWaitStrategy implements RenderWaitStrategy {
    private final long maxParkSliceNanos;

    ParkingRenderWaitStrategy(long maxParkSliceNanos) {
        if(maxParkSliceNanos <= 0) {
            throw new IllegalArgumentException(
                    "Maximum park slice must be positive: " + maxParkSliceNanos
            );
        }
        this.maxParkSliceNanos = maxParkSliceNanos;
    }

    @Override
    public void awaitUntil(
            long deadlineNanos,
            RendererClock clock,
            BooleanSupplier stopRequested
    ) {
        RendererClock checkedClock = Objects.requireNonNull(clock, "Renderer clock must not be null");
        BooleanSupplier checkedStop = Objects.requireNonNull(
                stopRequested,
                "Stop signal must not be null"
        );
        while(!Thread.currentThread().isInterrupted() && !checkedStop.getAsBoolean()) {
            long remainingNanos = deadlineNanos - checkedClock.nanoTime();
            if(remainingNanos <= 0) {
                return;
            }
            LockSupport.parkNanos(Math.min(remainingNanos, maxParkSliceNanos));
        }
    }
}
