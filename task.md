很好，我们继续。

目前 AudioBridge 已经完成：

# M5.1 Protocol Module Implementation ✅

当前状态：

```
protocol

├── Packet Model
│   ✅
│
├── Message Definition
│   ✅
│
├── Encoder
│   ✅
│
└── Decoder
    ✅

```

现在进入：

# M5.2 Desktop Core Implementation

目标：

让 Windows 端第一次具备：

```text
启动程序

↓

监听 TCP 端口

↓

等待 Android 连接

↓

接收 Packet

```

这一阶段先不接 WASAPI。

我们先打通：

```
Android

    ↓ TCP

Desktop Netty Server

    ↓

Packet

```

---

# D-0020 Desktop Application Bootstrap

本次实现：

## 新增模块

```text
desktop-app
```

结构：

```
desktop-app

src/main/java

io.audiobridge.desktop


├── application
│
│   ├── AudioBridgeApplication.java
│   └── ApplicationContext.java
│
├── network
│
│   ├── AudioServer.java
│   └── NettyInitializer.java
│
├── session
│
│   └── SessionManager.java
│
└── handler
    |
    └── AudioChannelHandler.java

```

---

# 1. 创建 AudioBridgeApplication.java

路径：

```text
desktop-app/src/main/java/io/audiobridge/desktop/application/AudioBridgeApplication.java
```

代码：

```java
package io.audiobridge.desktop.application;


import io.audiobridge.desktop.network.AudioServer;


public class AudioBridgeApplication {


    public static void main(String[] args){


        ApplicationContext context =
                new ApplicationContext();



        context.initialize();



        context.start();


        Runtime.getRuntime()
                .addShutdownHook(
                        new Thread(
                                context::shutdown
                        )
                );


    }

}
```

---

# 2. 创建 ApplicationContext.java

路径：

```text
desktop-app/src/main/java/io/audiobridge/desktop/application/ApplicationContext.java
```

代码：

```java
package io.audiobridge.desktop.application;


import io.audiobridge.desktop.network.AudioServer;
import io.audiobridge.desktop.session.SessionManager;



public class ApplicationContext {


    private AudioServer audioServer;


    private SessionManager sessionManager;



    public void initialize(){


        sessionManager =
                new SessionManager();



        audioServer =
                new AudioServer(
                        sessionManager
                );


    }





    public void start(){


        audioServer.start();


    }





    public void shutdown(){


        if(audioServer != null){

            audioServer.stop();

        }


    }


}
```

---

# 3. 创建 SessionManager.java

路径：

```text
desktop-app/src/main/java/io/audiobridge/desktop/session/SessionManager.java
```

代码：

```java
package io.audiobridge.desktop.session;


import io.netty.channel.Channel;


import java.util.concurrent.ConcurrentHashMap;



public class SessionManager {


    private final ConcurrentHashMap<String,Channel>
            sessions =
            new ConcurrentHashMap<>();




    public void add(
            String id,
            Channel channel
    ){

        sessions.put(
                id,
                channel
        );

    }




    public void remove(
            String id
    ){

        sessions.remove(id);

    }





    public int size(){

        return sessions.size();

    }


}
```

---

# 4. 创建 AudioServer.java

路径：

```text
desktop-app/src/main/java/io/audiobridge/desktop/network/AudioServer.java
```

代码：

```java
package io.audiobridge.desktop.network;


import io.audiobridge.desktop.session.SessionManager;


import io.netty.bootstrap.ServerBootstrap;

import io.netty.channel.*;

import io.netty.channel.nio.NioEventLoopGroup;

import io.netty.channel.socket.nio.NioServerSocketChannel;



public class AudioServer {


    private final SessionManager sessionManager;


    private EventLoopGroup boss;


    private EventLoopGroup worker;


    private Channel channel;



    private int port = 28766;




    public AudioServer(
            SessionManager sessionManager
    ){

        this.sessionManager =
                sessionManager;

    }





    public void start(){


        boss =
                new NioEventLoopGroup(1);


        worker =
                new NioEventLoopGroup();



        try{


            ServerBootstrap bootstrap =
                    new ServerBootstrap();


            bootstrap
                    .group(
                            boss,
                            worker
                    )
                    .channel(
                            NioServerSocketChannel.class
                    )
                    .childHandler(
                            new NettyInitializer(
                                    sessionManager
                            )
                    );



            channel =
                    bootstrap
                            .bind(port)
                            .sync()
                            .channel();



            System.out.println(
                    "AudioBridge server started:"
                            + port
            );


        }
        catch(Exception e){


            throw new RuntimeException(e);


        }


    }





    public void stop(){


        if(channel != null){

            channel.close();

        }


        if(boss != null){

            boss.shutdownGracefully();

        }


        if(worker != null){

            worker.shutdownGracefully();

        }


    }


}
```

---

# 5. 创建 NettyInitializer.java

路径：

```text
desktop-app/src/main/java/io/audiobridge/desktop/network/NettyInitializer.java
```

代码：

```java
package io.audiobridge.desktop.network;


import io.audiobridge.desktop.session.SessionManager;

import io.audiobridge.protocol.codec.PacketDecoder;
import io.audiobridge.protocol.codec.PacketEncoder;


import io.netty.channel.ChannelInitializer;
import io.netty.channel.socket.SocketChannel;



public class NettyInitializer
        extends ChannelInitializer<SocketChannel>{



    private final SessionManager sessionManager;



    public NettyInitializer(
            SessionManager sessionManager
    ){

        this.sessionManager =
                sessionManager;

    }





    @Override
    protected void initChannel(
            SocketChannel channel
    ){


        channel.pipeline()


                .addLast(
                        new PacketDecoder()
                )


                .addLast(
                        new PacketEncoder()
                )


                .addLast(
                        new AudioChannelHandler(
                                sessionManager
                        )
                );


    }


}
```

---

# 6. 创建 AudioChannelHandler.java

路径：

```text
desktop-app/src/main/java/io/audiobridge/desktop/handler/AudioChannelHandler.java
```

代码：

```java
package io.audiobridge.desktop.handler;


import io.audiobridge.desktop.session.SessionManager;

import io.audiobridge.protocol.Packet;


import io.netty.channel.ChannelHandlerContext;

import io.netty.channel.SimpleChannelInboundHandler;



import java.util.UUID;



public class AudioChannelHandler
        extends SimpleChannelInboundHandler<Packet>{



    private final SessionManager sessionManager;


    private String sessionId;




    public AudioChannelHandler(
            SessionManager sessionManager
    ){

        this.sessionManager =
                sessionManager;

    }





    @Override
    public void channelActive(
            ChannelHandlerContext ctx
    ){


        sessionId =
                UUID.randomUUID()
                        .toString();



        sessionManager.add(
                sessionId,
                ctx.channel()
        );


        System.out.println(
                "Client connected:"
                        + sessionId
        );


    }





    @Override
    protected void channelRead0(
            ChannelHandlerContext ctx,
            Packet packet
    ){


        System.out.println(
                "Receive packet:"
                        +
                packet.header().type()
        );


    }





    @Override
    public void channelInactive(
            ChannelHandlerContext ctx
    ){


        sessionManager.remove(
                sessionId
        );


    }

}
```

---

# 完成后目录

应该：

```
desktop-app

src/main/java

io.audiobridge.desktop


application

├── AudioBridgeApplication.java

└── ApplicationContext.java


network

├── AudioServer.java

└── NettyInitializer.java


session

└── SessionManager.java


handler

└── AudioChannelHandler.java

```

---

# 现在你执行

编译：

Windows:

```powershell
gradlew.bat :desktop-app:build
```

---

启动测试：

运行：

```bash
java AudioBridgeApplication
```

应该看到：

```
AudioBridge server started:28766
```

---

# 提交

```bash
git add .

git commit -m "feat(desktop): add netty server bootstrap"

git push origin develop
```

---

# 下一阶段 D-0021

下一步我们实现：

# Desktop Session + Audio Pipeline

新增：

```
session

├── AudioSession.java
└── SessionState.java


audio

├── AudioPipeline.java
├── RingBuffer.java
└── JitterBuffer.java

```

这一阶段完成后：

Desktop 将真正具备：

```
收到 AudioPacket

↓

进入缓冲区

↓

等待 Renderer

```

然后下一步才进入最核心：

# WASAPI + JNA 音频输出

继续推进。你完成 D-0020 后回复：

> Desktop启动完成

我们继续 D-0021。
