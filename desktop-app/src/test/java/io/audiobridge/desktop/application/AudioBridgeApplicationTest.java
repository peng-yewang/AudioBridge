package io.audiobridge.desktop.application;

import io.audiobridge.desktop.network.AudioServer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AudioBridgeApplicationTest {

    @Test
    void usesTheDefaultPortWhenNoArgumentIsProvided() {
        assertEquals(AudioServer.DEFAULT_PORT, AudioBridgeApplication.resolvePort(new String[0]));
    }

    @Test
    void acceptsAConfiguredTcpPortAsTheOnlyArgument() {
        assertEquals(30123, AudioBridgeApplication.resolvePort(new String[]{"30123"}));
    }

    @Test
    void rejectsInvalidPortArgumentsBeforeStartingNetty() {
        assertThrows(
                IllegalArgumentException.class,
                () -> AudioBridgeApplication.resolvePort(new String[]{"70000"})
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> AudioBridgeApplication.resolvePort(new String[]{"not-a-port"})
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> AudioBridgeApplication.resolvePort(new String[]{"28766", "extra"})
        );
    }
}
