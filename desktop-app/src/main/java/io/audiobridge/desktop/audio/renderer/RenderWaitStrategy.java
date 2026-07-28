package io.audiobridge.desktop.audio.renderer;

import java.util.function.BooleanSupplier;

@FunctionalInterface
interface RenderWaitStrategy {
    void awaitUntil(
            long deadlineNanos,
            RendererClock clock,
            BooleanSupplier stopRequested
    );
}
