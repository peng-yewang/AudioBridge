package io.audiobridge.desktop.handler;

import io.audiobridge.desktop.session.SessionManager;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class AudioChannelHandlerTest {

    @Test
    void closesAndRemovesTheSessionWhenThePipelineFails() {
        SessionManager sessions = new SessionManager();
        EmbeddedChannel channel = new EmbeddedChannel(new AudioChannelHandler(sessions));

        assertEquals(1, sessions.size());

        channel.pipeline().fireExceptionCaught(new IllegalArgumentException("bad packet"));
        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertEquals(0, sessions.size());
        channel.finishAndReleaseAll();
    }
}
