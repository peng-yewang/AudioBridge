package io.audiobridge.desktop.audio.wasapi;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NativeResourceStackTest {

    @Test
    void closesInReverseOrderAndSuppressesLaterFailures() {
        List<String> closed = new ArrayList<>();
        NativeResourceStack resources = new NativeResourceStack();
        resources.push(resource("enumerator", closed, null));
        resources.push(resource("device", closed, new IllegalStateException("device")));
        resources.push(resource("client", closed, new IllegalStateException("client")));

        RuntimeException failure = assertThrows(RuntimeException.class, resources::close);

        assertEquals(List.of("client", "device", "enumerator"), closed);
        assertEquals("client", failure.getMessage());
        assertEquals("device", failure.getSuppressed()[0].getMessage());

        resources.close();
        assertEquals(List.of("client", "device", "enumerator"), closed);
    }

    @Test
    void continuesCleanupWhenResourcesThrowTheSameFailureInstance() {
        List<String> closed = new ArrayList<>();
        IllegalStateException sharedFailure = new IllegalStateException("shared");
        NativeResourceStack resources = new NativeResourceStack();
        resources.push(resource("tail", closed, null));
        resources.push(resource("first", closed, sharedFailure));
        resources.push(resource("second", closed, sharedFailure));

        RuntimeException failure = assertThrows(RuntimeException.class, resources::close);

        assertEquals(sharedFailure, failure);
        assertEquals(List.of("second", "first", "tail"), closed);
    }

    private static AutoCloseable resource(
            String name,
            List<String> closed,
            RuntimeException failure
    ) {
        return () -> {
            closed.add(name);
            if(failure != null) {
                throw failure;
            }
        };
    }
}
