# AudioBridge 当前状态

> 审计日期：2026-07-27
> 审计分支：`develop`
> 当前阶段：协议与 Desktop Netty 接收骨架

## 已完成内容

- Gradle 多模块骨架：`common`、`protocol`、`desktop-app`。
- Java 21 toolchain 与 Gradle 8.14 wrapper。
- 协议固定 24 字节 Header，以及 `HANDSHAKE`、`AUDIO`、`HEARTBEAT`、`CONTROL` 四种消息模型。
- 基于 Netty 的 Packet Encoder/流式 Decoder，可处理 TCP 半包和粘包。
- Headless Desktop TCP Server，可在默认端口 `28766` 或命令行指定端口监听。
- Desktop 会话登记、异常连接关闭、Server 与 EventLoop 的可控关闭。
- 协议 14 个测试和 Desktop 6 个测试。

## 已修复问题

- 明确 `PacketHeader.payloadLength` 是 Header 之后的完整消息体长度，不包含 24 字节 Header。
- 明确 Audio payload 为 11 字节元数据加 PCM；默认 3,840 字节 PCM 对应 3,851 字节 payload、3,875 字节完整 frame。
- Encoder 根据实际消息计算编码长度并校验 Header 声明，防止声明长度与实际写入不一致。
- Decoder 在完整 frame 到达前不移动读指针，并在一次 TCP read 中持续解出全部完整 frame。
- 增加 Magic、协议版本、未知/保留类型、负数/超长 payload、固定消息精确长度、Control command 和 Audio 内层 `pcmLength` 校验。
- 将 64 KiB 统一定义为完整 frame 上限，因此 payload 上限为 65,512 字节。
- `DISCOVERY`、`DISCONNECT` 从“枚举存在但被静默跳过”改为明确的保留未实现类型；收到时报告协议错误。
- Desktop 补齐 JUnit 依赖和真实回环 socket 测试。
- Desktop bind 失败时回收 boss/worker EventLoop；正常 stop 会同步关闭监听 channel、活动会话和 EventLoop，且可重复调用。
- Pipeline 异常会关闭客户端，`channelInactive` 会清理会话。
- Desktop 应用增加 Gradle `application` 入口及单一端口参数校验。
- 协议文档已按实际 wire format 统一。

## 当前可运行状态

- `clean build` 可编译全部三个模块并执行全部测试。
- `protocol` 的四种已实现消息可以完成 `Packet -> Encoder -> bytes -> Decoder -> Packet` 往返。
- `desktop-app` 是无 UI 的 Netty receiver：

```powershell
.\gradlew.bat :desktop-app:run
.\gradlew.bat :desktop-app:run --args="30123"
```

- 当前入口启动后保持监听；`Ctrl+C` 触发 shutdown hook 并释放网络资源。
- JavaFX、JNA 与 WASAPI 仍是设计目标而不是当前运行时依赖。

## 尚未实现内容

- Android 模块、Compose UI、Foreground Service、AudioPlaybackCapture、Coroutines sender。
- UDP 设备发现及 `DISCOVERY` 消息最终 datagram schema。
- `DISCONNECT` reason schema 与优雅会话关闭消息。
- Handshake request/response、能力协商、版本兼容策略和会话准入状态机。
- Heartbeat 调度、ACK、超时检测和自动重连。
- PCM packet queue、jitter buffer、ring buffer、背压和丢帧策略。
- JavaFX Desktop UI、配置文件持久化和结构化日志。
- JNA/WASAPI 音频设备枚举与播放。

## 下一阶段建议

1. 先冻结 Discovery UDP datagram 与 Handshake request/response 的可互操作 schema，并增加跨语言 golden-vector 测试。
2. 在 Desktop 增加显式 Session 状态机、Handshake gate、Heartbeat timeout；在进入 streaming 前拒绝 Audio。
3. 实现有容量上限的 PCM queue/ring buffer，先用假的 renderer 做长时间与背压测试。
4. 再实现 WASAPI backend，保持 Netty EventLoop 不执行播放、阻塞 IO 或高开销日志。
5. Desktop 接收链路稳定后再实现 Android capture/sender，复用同一组 wire-format 测试向量。

## 实际验证命令

```powershell
.\gradlew.bat projects
.\gradlew.bat clean build
.\gradlew.bat :protocol:test
.\gradlew.bat :desktop-app:test
```

审计环境的默认 JVM 是 Java 17，且沙箱不允许 Gradle 读取用户级缓存。因此本次执行时显式设置本机 Corretto 21 `JAVA_HOME`，并使用仓库内被 `.gitignore` 排除的离线 Gradle cache；命令对应的 Gradle task 与上面完全相同。这是审计运行环境约束，不是仓库代码要求。

## 当前风险

- Audio decode 当前每帧创建 `byte[]` 并复制 PCM；正确性已覆盖，但高频率下的 GC/延迟需要在真实流量基准后优化。
- 尚无身份认证、TLS、CRC 或应用层重同步；当前策略是协议错误立即关闭连接，适用于受信 LAN 的早期版本。
- 尚无流控与有界音频缓冲；真正接入 PCM 播放前必须避免无限队列和 EventLoop 阻塞。
- 当前输出使用 `System.out/err`；高频 Audio 路径在后续接入结构化日志时不得逐包记录。
- 仅验证了本机回环 TCP 生命周期，尚未进行 Android/Windows 跨设备、Wi-Fi 抖动、8 小时稳定性与 50 ms 延迟验收。
