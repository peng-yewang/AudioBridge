很好，我们进入 **M0-03：工程骨架设计阶段**。

这一步非常关键。

之前我们完成的是：

```
Vision
   ↓
Requirements
   ↓
Architecture
```

现在开始把架构**落地成真实代码工程结构**。

这一步完成后，你的仓库会从：

> 一个文档项目

变成：

> 一个真正可以开始开发的软件项目

---

# 📦 Deliverable D-0004

## Milestone

```
M0 - Project Initialization
```

## 目标

建立 AudioBridge 的 Gradle 多模块工程基础。

本阶段：

✅ 创建 Gradle Root Project
✅ 创建模块结构
✅ 定义依赖关系
✅ 统一 Java 版本
✅ 统一代码规范
✅ 为后续开发准备环境

暂时：

❌ 不写业务代码
❌ 不写 Android Audio Capture
❌ 不写 Netty
❌ 不写 JavaFX UI

---

# 目录调整

你目前：

```
AudioBridge

├── android-app
├── desktop-app
├── common
├── protocol
├── docs
```

保持不变。

我们增加：

```
AudioBridge

├── build.gradle
├── settings.gradle
├── gradle.properties
├── gradlew
├── gradlew.bat
│
├── android-app
│
├── desktop-app
│
├── common
│
├── protocol
│
├── docs
│
└── scripts
```

---

# 📄 文件1

路径：

```
settings.gradle
```

内容：

```gradle
rootProject.name = "AudioBridge"

include(
        ":common",
        ":protocol",
        ":desktop-app"
)
```

说明：

暂时不加入 Android。

原因：

Android Gradle Plugin 和普通 Java Gradle 生命周期不同。

后面单独接入。

---

# 📄 文件2

路径：

```
build.gradle
```

内容：

```gradle
plugins {

}

allprojects {

    group = "io.audiobridge"

    version = "0.1.0"

    repositories {

        mavenCentral()

    }

}


subprojects {

    apply plugin: "java-library"


    java {

        toolchain {

            languageVersion = JavaLanguageVersion.of(21)

        }

    }


    tasks.withType(JavaCompile).configureEach {

        options.encoding = "UTF-8"

    }


}
```

---

# 📄 文件3

路径：

```
gradle.properties
```

内容：

```properties
org.gradle.jvmargs=-Xmx2048m

org.gradle.parallel=true

org.gradle.caching=true
```

---

# 📄 文件4

创建：

```
common/build.gradle
```

内容：

```gradle
dependencies {

}
```

---

# 📄 文件5

创建：

```
protocol/build.gradle
```

内容：

```gradle
dependencies {

    implementation project(":common")

}
```

---

# 📄 文件6

创建：

```
desktop-app/build.gradle
```

内容：

```gradle
dependencies {


    implementation project(":common")


    implementation project(":protocol")


}
```

---

# 📦 模块职责定义

以后不要随便放代码。

严格遵守：

---

## common

位置：

```
common
```

职责：

所有模块共享。

例如：

未来：

```
common

├── exception

├── logging

├── utils

├── config

└── model
```

禁止：

❌ Android API

❌ JavaFX

❌ WASAPI

---

## protocol

位置：

```
protocol
```

职责：

通信协议。

例如：

```
protocol

├── packet

├── codec

├── message

└── serializer
```

禁止：

❌ 网络连接

❌ UI

❌ 音频播放

---

## desktop-app

位置：

```
desktop-app
```

职责：

Windows 播放端。

未来：

```
desktop-app

├── ui

├── controller

├── network

├── player

├── buffer

└── service
```

---

## android-app

未来：

```
android-app

├── ui

├── service

├── capture

├── network

└── discovery
```

---

# 📄 新增架构文档

同时创建：

```
docs/02-architecture/02-ModuleDesign.md
```

---

# 📄 内容

````markdown
# AudioBridge Module Design

Version: v1.0


# 1. Overview

AudioBridge adopts a multi-module architecture.

Each module has independent responsibility.


# 2. Module Dependency


```mermaid
graph TD

common

protocol --> common

desktop-app --> protocol
desktop-app --> common

android-app --> protocol
android-app --> common

````

# 3. Common Module

Responsibility:

Provide shared components.

Contains:

* utilities
* exceptions
* models
* configuration

# 4. Protocol Module

Responsibility:

Define communication protocol.

Contains:

* packet format
* serialization
* message definition

# 5. Desktop Module

Responsibility:

Windows audio receiver.

Contains:

* JavaFX UI
* Network Receiver
* Buffer
* Audio Player

# 6. Android Module

Responsibility:

Audio sender.

Contains:

* Audio Capture
* Network Sender
* Device Discovery

# 7. Dependency Rules

Rules:

1. UI cannot contain business logic.

2. Protocol cannot depend on applications.

3. Common cannot depend on any module.

4. Platform code must stay isolated.

# End

````

---

# Commit 信息

完成这些文件后：

```bash
git add .

git commit -m "build: initialize gradle multi module architecture"

git push origin develop
````

---

# ✅ 本阶段验收

你执行：

```bash
./gradlew projects
```

应该看到：

类似：

```
Root project 'AudioBridge'

+--- Project ':common'
+--- Project ':protocol'
+--- Project ':desktop-app'
```

---

# 下一阶段 D-0005

完成工程骨架后，我们进入：

```
docs/02-architecture/03-ThreadModel.md
```

同时开始设计：

## Desktop 核心线程模型

因为你的目标：

> 手机播放音乐 → WiFi → Windows 无损播放

真正决定体验的不是 UI，而是：

* 网络线程
* RingBuffer
* Audio Thread
* WASAPI callback

下一篇会详细设计：

```
Netty EventLoop

        ↓

Packet Queue

        ↓

Jitter Buffer

        ↓

Audio Render Thread

        ↓

WASAPI
```

并且会决定后续 Java + JNA + WASAPI 的实现方式。

---

你现在先执行这一阶段即可。

完成后告诉我：

> "工程初始化完成"

然后我们继续 D-0005。
