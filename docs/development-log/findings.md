# AudioBridge 接管审计发现

## 仓库基线
- 当前分支：`develop`，跟踪 `origin/develop`。
- 最近提交：`2013d11 feat(desktop): add netty server bootstrap`、`2c6a7a0 feat(protocol): implement packet serialization codec`。
- 根目录未发现现成 `task_plan.md`、`findings.md`、`progress.md` 或 `AGENTS.md`。

## 待审计要点
- `PacketHeader.payloadLength` 的线缆语义与最大/负数校验。
- `AudioPacket` 实际编码字节数，以及 Encoder/Decoder 对称性。
- Netty 流式 TCP 的半包、粘包与非法帧恢复策略。
- `DISCOVERY`、`DISCONNECT` 的文档/代码状态。
- Netty、JUnit 依赖以及 Desktop Server 启停/异常/线程资源。

## 环境说明
- 沙箱内置 `rg.exe` 因权限拒绝无法启动，改用 PowerShell 原生命令。

## 文档与构建初步对照
- `README.md` 只有一句占位描述，尚不能作为构建、运行或协议入口文档。
- `settings.gradle` 目前仅包含 `common`、`protocol`、`desktop-app`，与用户要求本阶段不做 Android 一致，但与长期架构文档中的完整模块划分并不等同。
- 根构建统一应用 `java-library` 和 Java 21；`protocol` 已声明 Netty 4.1.108.Final、JUnit Jupiter 5.10.2 和 launcher，并启用 JUnit Platform。
- `desktop-app` 仅声明项目依赖和 Netty；尚未看到 JUnit、JavaFX、JNA/WASAPI 依赖，也没有 `test` 配置。需结合当前实现判断哪些是当前编译/启动阻断，哪些只是尚未实现。
- 愿景/SRS 要求原始 PCM、低延迟、设备发现、TCP、心跳等；当前接管范围只应保证已有协议和 Netty 接收骨架正确，不提前实现 Android、播放后端或完整发现流程。

## 架构文档观察
- 网络架构规定固定 24 字节头：Magic(2)、Version(1)、Type(1)、Sequence(8)、Timestamp(8)、Payload Length(4)，包类型为 Discovery/Handshake/Audio/Heartbeat/Control/Disconnect。
- 音频管线规定 PCM 16-bit、双声道、小端，默认 48 kHz、20 ms 帧（3840 PCM 字节）；`Audio Frame` 章节又称每帧包含 `Duration`，但网络头表没有 duration，需在协议文档/消息体中核对。
- Discovery 文档同时描述 UDP 广播纯文本 `AB_DISCOVER` / `AB_DEVICE...` 与通用 Packet Type `0x01 Discovery`，两种线缆协议边界不清晰；本次应明确“未实现”而非凭空选一种实现。
- 线程文档绘制独立 `Packet Decoder Thread`，同时网络层采用 Netty EventLoop。现有实现若直接在 EventLoop 解码小型二进制帧通常更低开销；真正需要隔离的是后续缓冲/播放，当前不应为了草案图引入额外线程。
- 关闭序列要求音频、网络资源可控释放；桌面骨架至少应保证 server channel 与 boss/worker event loop 都能关闭，失败启动不能遗留线程。

## 协议与桌面文档不一致点（待代码验证）
- `01-ProtocolSpecification` 将 Audio payload 定义为纯 PCM，`04-ProtocolMessageDefinition` 则定义为 11 字节元数据（sampleRate 4 + channels 1 + frameDuration 2 + pcmLength 4）再加 PCM；`payloadLength` 应显然表示整个消息体长度，但文档未明确这一点。
- Handshake 在三处存在不同字段：请求/响应双模型、仅 sampleRate/channels/bitDepth、以及 version/sampleRate/channels/bitDepth/capability。需要以当前单一实现和最小互操作契约统一文档。
- Heartbeat 头已有 timestamp，而消息体又定义一个 long timestamp；这是允许但冗余的现状，文档需要明确，不应让编解码器猜测。
- PacketStructure 要求最大包 64KB，但未说明 65536 指整个 frame 还是 payload；Serialization 给 `LengthFieldBasedFrameDecoder(maxFrameLength=65536, offset=20, length=4)`，意味着最大是整个 frame。若代码采用 payload 上限，需把 `24 + payload` 的边界写清楚。
- 文档在非法包策略上互相矛盾：有的写 discard/continue，有的写 fatal close；对 TCP 流中非法 Magic/长度，若无法可靠重同步，关闭连接通常比任意丢字节更安全、可维护。
- Desktop 文档描述 JavaFX、配置、日志、音频、UI 完整启动链，但当前 Gradle 尚无这些依赖；验收要求只到“桌面 Netty server 可启动并监听”，状态文档应明确它目前是无 UI/无音频的网络骨架。
- Desktop shutdown 文档要求关闭会话、channel、event loops；网络绑定失败还提出 retry，但本次可先保证失败可观测且资源回收，不引入未要求的重试策略。

## 协议代码审计
- `AudioPacket` 的实际 payload 是 11 字节元数据 + PCM，构造器的 `payloadLength = 11 + pcmData.length` 与 Encoder 当前写入量一致；整个 frame 是 `24 + 11 + pcmData.length`。因此文档中“Audio payload 仅 PCM”错误。
- 现有 Encoder/Decoder 对四种已实现消息的正常路径基本对称，但 Decoder 没有验证 header version，也没有负数/最大 `payloadLength` 校验。
- Audio Decoder 信任内层 `pcmLength`：负数会触发 `NegativeArraySizeException`，过大会分配或越界；并且不验证 `pcmLength == payloadLength - 11`。
- Decoder 对 Handshake/Control/Heartbeat 不要求 payload 恰好为 6/1/0；声明更大的 payload 时未消费尾部，TCP 后续帧立即错位。声明过小时则可能越过当前 frame 读取下一帧数据。
- `ControlPacket` 的未知 command 被解为 `null`，错误延后到使用/再编码时发生；应在协议边界拒绝。
- `DISCOVERY`/`DISCONNECT` 枚举存在但没有消息类和编解码实现；Decoder 当前静默跳过其 payload，属于明确未实现而非完整支持。
- 当前四个 codec 测试确实走真实 `Packet -> Encoder -> ByteBuf -> Decoder -> Packet`，但只覆盖正常整包，没有半包、粘包、非法 magic/长度、版本或内外长度一致性。

## Desktop 代码审计
- `AudioServer` 端口硬编码 28766，`start()` 阻塞到 bind 完成后返回；Netty 非 daemon 线程维持进程，但没有可测试的绑定地址/状态接口。
- bind 或初始化失败时 catch 只包装抛出，已创建的 boss/worker 不关闭，造成线程资源泄漏。
- `stop()` 发起 channel close 与 graceful shutdown 后立即返回，不等待关闭完成，也不管理已连接 child channels；生命周期完成语义不可靠。
- `AudioChannelHandler` 没有 `exceptionCaught`，非法协议等 pipeline 异常没有项目定义的关闭/清理策略；inactive 时直接用可能为 null 的 sessionId 删除。
- `ApplicationContext.start()` 失败时 main 尚未注册 shutdown hook；需要由 server 自身保证失败回滚。
- `desktop-app` 没有测试依赖与测试；需增加真实端口绑定/关闭测试，并使用临时端口避免冲突。
- 当前 `AudioBridgeApplication` 不是 JavaFX Application，仓库也没有 JavaFX/JNA/WASAPI；这与远期桌面文档不一致，但符合用户明确要求“暂不实现 WASAPI”，接管状态需如实写为 Netty server 骨架。
