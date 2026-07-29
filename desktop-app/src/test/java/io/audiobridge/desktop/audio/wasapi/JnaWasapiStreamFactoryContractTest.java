package io.audiobridge.desktop.audio.wasapi;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.WinNT;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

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
}
