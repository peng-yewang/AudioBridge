package io.audiobridge.protocol.codec;


import io.audiobridge.protocol.message.*;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;



public class PacketCodecTest {


    @Test
    public void testAudioPacketCodec() {

        EmbeddedChannel channel = new EmbeddedChannel(
                new PacketEncoder(),
                new PacketDecoder()
        );


        byte[] pcm = new byte[]{1, 2, 3, 4, 5, 6, 7, 8};

        AudioPacket original = new AudioPacket(
                1001L,
                123456789L,
                48000,
                (byte) 2,
                (short) 20,
                pcm
        );


        assertTrue(channel.writeOutbound(original));


        Object encoded = channel.readOutbound();

        assertNotNull(encoded);


        assertTrue(channel.writeInbound(encoded));


        AudioPacket decoded = channel.readInbound();

        assertNotNull(decoded);


        assertEquals(1001L, decoded.header().sequence());

        assertEquals(123456789L, decoded.header().timestamp());

        assertEquals(48000, decoded.sampleRate());

        assertEquals((byte) 2, decoded.channels());

        assertEquals((short) 20, decoded.frameDuration());

        assertArrayEquals(pcm, decoded.pcmData());

    }


    @Test
    public void testHeartbeatPacketCodec() {

        EmbeddedChannel channel = new EmbeddedChannel(
                new PacketEncoder(),
                new PacketDecoder()
        );


        HeartbeatPacket original = new HeartbeatPacket(2002L, 987654321L);


        assertTrue(channel.writeOutbound(original));

        Object encoded = channel.readOutbound();

        assertTrue(channel.writeInbound(encoded));


        HeartbeatPacket decoded = channel.readInbound();

        assertNotNull(decoded);

        assertEquals(2002L, decoded.header().sequence());

        assertEquals(987654321L, decoded.header().timestamp());

    }


    @Test
    public void testHandshakePacketCodec() {

        EmbeddedChannel channel = new EmbeddedChannel(
                new PacketEncoder(),
                new PacketDecoder()
        );


        HandshakePacket original = new HandshakePacket(3003L, 111222333L, 48000, (byte) 2, (byte) 16);


        assertTrue(channel.writeOutbound(original));

        Object encoded = channel.readOutbound();

        assertTrue(channel.writeInbound(encoded));


        HandshakePacket decoded = channel.readInbound();

        assertNotNull(decoded);

        assertEquals(3003L, decoded.header().sequence());

        assertEquals(48000, decoded.sampleRate());

        assertEquals((byte) 2, decoded.channels());

        assertEquals((byte) 16, decoded.bitDepth());

    }


    @Test
    public void testControlPacketCodec() {

        EmbeddedChannel channel = new EmbeddedChannel(
                new PacketEncoder(),
                new PacketDecoder()
        );


        ControlPacket original = new ControlPacket(4004L, 444555666L, ControlPacket.ControlCommand.START);


        assertTrue(channel.writeOutbound(original));

        Object encoded = channel.readOutbound();

        assertTrue(channel.writeInbound(encoded));


        ControlPacket decoded = channel.readInbound();

        assertNotNull(decoded);

        assertEquals(4004L, decoded.header().sequence());

        assertEquals(ControlPacket.ControlCommand.START, decoded.command());

    }

}
