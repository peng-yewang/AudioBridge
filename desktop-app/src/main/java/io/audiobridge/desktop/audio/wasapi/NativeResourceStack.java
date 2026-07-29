package io.audiobridge.desktop.audio.wasapi;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

final class NativeResourceStack implements AutoCloseable {
    private final Deque<AutoCloseable> resources = new ArrayDeque<>();
    private boolean closed;

    <T extends AutoCloseable> T push(T resource) {
        Objects.requireNonNull(resource, "Native resource must not be null");
        if(closed) {
            throw new IllegalStateException("Native resource stack is already closed");
        }
        resources.push(resource);
        return resource;
    }

    @Override
    public void close() {
        if(closed) {
            return;
        }
        closed = true;

        Throwable firstFailure = null;
        while(!resources.isEmpty()) {
            try {
                resources.pop().close();
            } catch(Throwable failure) {
                if(firstFailure == null) {
                    firstFailure = failure;
                } else if(firstFailure != failure) {
                    firstFailure.addSuppressed(failure);
                }
            }
        }

        if(firstFailure != null) {
            rethrow(firstFailure);
        }
    }

    private static void rethrow(Throwable failure) {
        if(failure instanceof RuntimeException runtimeFailure) {
            throw runtimeFailure;
        }
        if(failure instanceof Error error) {
            throw error;
        }
        throw new IllegalStateException("Failed to close native resource", failure);
    }
}
