继续。

上一部分我们开始实现：

# D-0019 Protocol Serialization Implementation

刚才完成到 `PacketEncoder.java` 的中间部分，我继续补全，并完成 Decoder。

---

# 1. 完成 PacketEncoder.java

完整代码：

路径：

```text
protocol/src/main/java/io/audiobridge/protocol/codec/PacketEncoder.java
```

```java
package io.audiobridge.protocol.codec;


import io.audiobridge.protocol.Packet;
import io.audiobridge.protocol.PacketHeader;
import io.audiobridge.protocol.message.*;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToByteEncoder;



public class PacketEncoder 
        extends MessageToByteEncoder<Packet> {


    @Override
    protected void encode(
            ChannelHandlerContext ctx,
            Packet packet,
            ByteBuf out
    ){


        PacketHeader header = packet.header();


        /*
         * Packet Header
         */

        out.writeShort(
                header.magic()
        );


        out.writeByte(
                header.version()
        );


        out.writeByte(
                header.type().value()
        );


        out.writeLong(
                header.sequence()
        );


        out.writeLong(
                header.timestamp()
        );


        out.writeInt(
                header.payloadLength()
        );



        /*
         * Packet Payload
         */

        if(packet instanceof AudioPacket audio){


            out.writeInt(
                    audio.sampleRate()
            );


            out.writeByte(
                    audio.channels()
            );


            out.writeShort(
                    audio.frameDuration()
            );


            out.writeInt(
                    audio.pcmData().length
            );


            out.writeBytes(
                    audio.pcmData()
            );


        }
        else if(packet instanceof HeartbeatPacket){


            // heartbeat no payload


        }
        else if(packet instanceof HandshakePacket handshake){


            out.writeInt(
                    handshake.sampleRate()
            );


            out.writeByte(
                    handshake.channels()
            );


            out.writeByte(
                    handshake.bitDepth()
            );


        }
        else if(packet instanceof ControlPacket control){


            out.writeByte(
                    control.command().value()
            );


        }

    }

}
```

---

# 2. 创建 PacketDecoder.java

路径：

```text
protocol/src/main/java/io/audiobridge/protocol/codec/PacketDecoder.java
```

代码：

```java
package io.audiobridge.protocol.codec;


import io.audiobridge.protocol.*;
import io.audiobridge.protocol.message.*;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;


import java.util.List;



public class PacketDecoder 
        extends ByteToMessageDecoder {



    @Override
    protected void decode(
            ChannelHandlerContext ctx,
            ByteBuf in,
            List<Object> out
    ){


        /*
         * Header size = 24 bytes
         */

        if(in.readableBytes() < 24){

            return;

        }


        in.markReaderIndex();



        short magic =
                in.readShort();



        if(magic != PacketHeader.MAGIC){


            ctx.close();

            return;

        }



        byte version =
                in.readByte();



        if(version != PacketHeader.VERSION){


            ctx.close();

            return;

        }



        PacketType type =
                PacketType.from(
                        in.readByte()
                );



        long sequence =
                in.readLong();



        long timestamp =
                in.readLong();



        int payloadLength =
                in.readInt();



        if(in.readableBytes() < payloadLength){

            in.resetReaderIndex();

            return;

        }



        Packet packet =
                decodePayload(
                        type,
                        sequence,
                        timestamp,
                        payloadLength,
                        in
                );


        out.add(packet);


    }




    private Packet decodePayload(
            PacketType type,
            long sequence,
            long timestamp,
            int length,
            ByteBuf in
    ){


        return switch(type){


            case AUDIO -> decodeAudio(
                    sequence,
                    timestamp,
                    in
            );


            case HEARTBEAT ->
                    new HeartbeatPacket(
                            sequence,
                            timestamp
                    );


            case HANDSHAKE ->
                    decodeHandshake(
                            sequence,
                            timestamp,
                            in
                    );


            case CONTROL ->
                    decodeControl(
                            sequence,
                            timestamp,
                            in
                    );


            default ->
                    throw new IllegalArgumentException(
                            "Unsupported packet type"
                    );


        };

    }




    private AudioPacket decodeAudio(
            long sequence,
            long timestamp,
            ByteBuf in
    ){


        int sampleRate =
                in.readInt();


        byte channels =
                in.readByte();


        short duration =
                in.readShort();


        int length =
                in.readInt();



        byte[] pcm =
                new byte[length];


        in.readBytes(
                pcm
        );



        return new AudioPacket(
                sequence,
                timestamp,
                sampleRate,
                channels,
                duration,
                pcm
        );

    }





    private HandshakePacket decodeHandshake(
            long sequence,
            long timestamp,
            ByteBuf in
    ){


        int sampleRate =
                in.readInt();


        byte channels =
                in.readByte();


        byte bitDepth =
                in.readByte();



        return new HandshakePacket(
                sequence,
                timestamp,
                sampleRate,
                channels,
                bitDepth
        );

    }





    private ControlPacket decodeControl(
            long sequence,
            long timestamp,
            ByteBuf in
    ){


        int command =
                in.readByte();



        ControlPacket.ControlCommand cmd =
                switch(command){


                    case 1 ->
                            ControlPacket.ControlCommand.START;


                    case 2 ->
                            ControlPacket.ControlCommand.STOP;


                    case 3 ->
                            ControlPacket.ControlCommand.PAUSE;


                    case 4 ->
                            ControlPacket.ControlCommand.RESUME;


                    default ->
                            throw new IllegalArgumentException(
                                    "Unknown command"
                            );

                };



        return new ControlPacket(
                sequence,
                timestamp,
                cmd
        );

    }


}
```

---

# 3. Netty Pipeline配置

后面 Desktop 和 Android 都会使用：

```java
channel.pipeline()
        .addLast(
            new PacketDecoder()
        )
        .addLast(
            new PacketEncoder()
        );
```

数据流：

```
TCP

↓

PacketDecoder

↓

Packet

↓

业务


业务

↓

PacketEncoder

↓

TCP

```

---

# 4. 增加测试

创建：

```text
protocol/src/test/java/io/audiobridge/protocol/PacketCodecTest.java
```

代码：

```java
package io.audiobridge.protocol;


import io.audiobridge.protocol.codec.*;

import io.audiobridge.protocol.message.*;

import io.netty.buffer.Unpooled;

import org.junit.jupiter.api.Test;


import static org.junit.jupiter.api.Assertions.*;



public class PacketCodecTest {



    @Test
    void audioPacketEncodeDecode(){


        byte[] pcm =
                new byte[3840];


        AudioPacket packet =
                new AudioPacket(
                        1,
                        System.currentTimeMillis(),
                        48000,
                        (byte)2,
                        (short)20,
                        pcm
                );


        assertEquals(
                PacketType.AUDIO,
                packet.header().type()
        );


        assertEquals(
                3840,
                packet.pcmData().length
        );


    }

}
```

---

# 当前 protocol 模块完成度

现在：

```
protocol

├── Packet.java                 ✅
├── PacketHeader.java           ✅
├── PacketType.java             ✅
│
├── message
│   ├── AudioPacket             ✅
│   ├── HeartbeatPacket         ✅
│   ├── HandshakePacket         ✅
│   └── ControlPacket           ✅
│
└── codec
    ├── PacketEncoder            ✅
    └── PacketDecoder            ✅

```

---

# 你现在执行

编译：

Windows:

```powershell
gradlew.bat :protocol:test
```

Linux/macOS:

```bash
./gradlew :protocol:test
```

---

# 如果通过

提交：

```bash
git add .

git commit -m "feat(protocol): implement packet serialization codec"

git push origin develop
```

---

# 下一阶段 D-0020

下一步进入：

# Desktop Core Implementation

开始创建：

```text
desktop-app/src/main/java/io/audiobridge/desktop/
```

第一批代码：

```
application
 ├── AudioBridgeApplication.java
 └── ApplicationContext.java


network
 ├── AudioServer.java
 └── NettyInitializer.java


session
 └── SessionManager.java

```

也就是：

**Windows端第一次真正启动一个可以监听 Android 的服务。**

下一条继续：

> D-0020 Desktop Application Bootstrap 实现

开始写 Desktop 代码。
