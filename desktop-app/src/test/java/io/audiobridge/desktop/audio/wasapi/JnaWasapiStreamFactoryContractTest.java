package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.WinNT;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JnaWasapiStreamFactoryContractTest {

    @Test
    void createsAutoResetRenderEventAndManualResetStopEvent() {
        List<Boolean> manualResetArguments = new ArrayList<>();
        List<WinEvent> createdEvents = new ArrayList<>();
        JnaWasapiStreamFactory factory = new JnaWasapiStreamFactory(manualReset -> {
            manualResetArguments.add(manualReset);
            WinEvent event = new WinEvent(new WinNT.HANDLE(
                    Pointer.createConstant(createdEvents.size() + 1L)
            ));
            createdEvents.add(event);
            return event;
        });

        JnaWasapiStreamFactory.EndpointEvents events =
                factory.createEndpointEvents(new NativeResourceStack());

        assertEquals(List.of(false, true), manualResetArguments);
        assertSame(createdEvents.get(0), events.renderEvent());
        assertSame(createdEvents.get(1), events.stopEvent());
    }

    @Test
    void releasesActivatedAudioClientPointerWhenWrapperConstructionFails() {
        Pointer activatedPointer = Pointer.createConstant(0x1234L);
        IllegalStateException constructionFailure =
                new IllegalStateException("wrapper construction failed");
        List<Pointer> releasedPointers = new ArrayList<>();

        IllegalStateException thrown = assertThrows(
                IllegalStateException.class,
                () -> JnaWasapiStreamFactory.constructActivatedAudioClient(
                        activatedPointer,
                        ignored -> {
                            throw constructionFailure;
                        },
                        releasedPointers::add
                )
        );

        assertSame(constructionFailure, thrown);
        assertEquals(List.of(activatedPointer), releasedPointers);
    }

    @Test
    void suppressesReleaseFailureWhenActivatedAudioClientWrapperConstructionFails() {
        Pointer activatedPointer = Pointer.createConstant(0x5678L);
        IllegalStateException constructionFailure =
                new IllegalStateException("wrapper construction failed");
        IllegalStateException releaseFailure = new IllegalStateException("release failed");

        IllegalStateException thrown = assertThrows(
                IllegalStateException.class,
                () -> JnaWasapiStreamFactory.constructActivatedAudioClient(
                        activatedPointer,
                        ignored -> {
                            throw constructionFailure;
                        },
                        ignored -> {
                            throw releaseFailure;
                        }
                )
        );

        assertSame(constructionFailure, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertSame(releaseFailure, thrown.getSuppressed()[0]);
    }
}
