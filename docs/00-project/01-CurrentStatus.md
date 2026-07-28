# AudioBridge 当前状态

> 更新日期：2026-07-28
> 当前分支：`feature/desktop-audio-core`
> 基线：已推送的 `develop` 提交 `1c882b5`
> 当前阶段：Desktop Audio Core

## 已完成内容

- Gradle 多模块骨架：`common`、`protocol`、`desktop-app`。
- Java 21 toolchain 与 Gradle 8.14 wrapper。
- 24 字节协议 Header，以及 `HANDSHAKE`、`AUDIO`、`HEARTBEAT`、`CONTROL` 四种消息模型和对称 codec。
- TCP 半包/粘包、Magic、版本、类型、负数/超长长度和消息内层长度校验。
- Headless Desktop Netty Server，可监听默认端口 `28766` 或命令行指定端口。
- `ChannelId -> AudioSession` 会话管理及显式事件驱动状态机。
- 握手 gate：只接受 PCM 48000 Hz、双声道、signed 16-bit little-endian。
- 固定容量、sample-frame 对齐、SPSC PCM RingBuffer。
- 不等待锁的生产/消费路径、overflow 丢弃最旧帧、contention 丢弃整次输入和完整指标。
- 不依赖 Netty/JavaFX/JNA/WASAPI 的 `AudioPipeline`。
- HANDSHAKE/AUDIO/HEARTBEAT/CONTROL 路由、异常关闭及幂等 Session/Pipeline 清理。
- Server-wide Session 关闭通过各 Channel EventLoop 串行执行；应用关闭线程只在异步聚合结果上等待。
- AudioPipeline 使用短生命周期读写锁协调 `accept` 与 `stop/reset`，保证生命周期方法返回后不存在迟到写入。

## Desktop Session 状态

当前状态集合：

```text
CONNECTED
NEGOTIATING
READY
STREAMING
CLOSING
CLOSED
FAILED
```

主要转换：

```text
channelActive
    -> CONNECTED
    -> HANDSHAKE_RECEIVED / NEGOTIATING
    -> HANDSHAKE_ACCEPTED / READY
    -> first valid AUDIO_RECEIVED / STREAMING
```

- 重复握手、握手前 AUDIO、格式不兼容和非法状态 CONTROL 进入 `FAILED` 并关闭 Channel。
- 格式合法但当前未支持的 CONTROL 在 `READY/STREAMING` 中记录 warning 和指标后忽略。
- 正常 `channelInactive` 结束于 `CLOSED`。
- 协议或 Pipeline 错误结束于 `FAILED`；失败原因保持可观察。
- `CLOSED` 和 `FAILED` 均停止 Pipeline，SessionManager 移除映射后释放会话对象图。

## 临时握手方案与协议状态

Desktop Audio Core 阶段没有新增 Wire ACK：

- `HANDSHAKE` 仍仅表示 Android -> Desktop 请求。
- Desktop 验证成功后只在本地进入 `READY`。
- 验证失败时记录原因并关闭 Channel。
- TCP 顺序保证先处理握手，再处理随后发送的 AUDIO。

这是本阶段的临时方案。AudioBridge Protocol v1 尚未冻结。Android 端实现前必须设计独立的 `HandshakeResponse` 或通用响应消息，并同步协议文档、Encoder、Decoder、兼容说明和往返测试。未来不得复用或重载现有六字节 Handshake 请求载荷表达响应。

本阶段没有修改 Wire 字段、包类型或 payload 长度。

## PCM RingBuffer 行为

- 默认每个 Session 容量为 19200 字节，即固定格式下 100 ms PCM。
- 底层是构造时分配的固定 `byte[]`，不会无限增长。
- `read/write` 使用非公平 `ReentrantLock.tryLock`，不会等待数据或锁。
- 读锁竞争返回 0，由未来 Renderer 补静音。
- 写锁竞争丢弃整个传入 PCM 写入并计入 `contentionDroppedBytes`。
- overflow 丢弃最旧的完整四字节 sample frame。
- 单次输入超过容量时只保留最新的容量大小对齐后缀。
- 正常读写不创建临时 `byte[]`；metrics 创建不可变快照。

指标包括容量、当前缓冲字节、总写入/读取字节、overflow 次数、overflow 丢弃字节、contention 丢弃字节、underflow 次数和高水位。

## 当前可运行状态

Desktop 仍是无 UI 的 Netty receiver：

```powershell
.\gradlew.bat :desktop-app:run
.\gradlew.bat :desktop-app:run --args="30123"
```

启动后可以接受 TCP 连接、创建 Session、校验握手、接收并缓冲合法 PCM、更新心跳活动时间，并按状态处理 CONTROL。当前没有 Renderer，因此不会将缓冲 PCM 播放到音频设备。

JavaFX、JNA 与 WASAPI 仍是设计目标而不是当前运行时依赖。

## 本阶段测试结果

| Module | Test suites | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|---:|
| `protocol` | 2 | 14 | 0 | 0 | 0 |
| `desktop-app` | 9 | 48 | 0 | 0 | 0 |
| **Total** | **11** | **62** | **0** | **0** | **0** |

Desktop 测试覆盖：

- RingBuffer 空读、基础读写、环绕、满容量、overflow、oversized input、underflow、对齐、非法参数、重复环绕和 reset。
- 锁竞争丢弃指标。
- 至少 100000 个连续 patterned sample frame 的 SPSC 并发完整性；允许明确记录的丢帧，不允许半帧、撕裂或乱序。
- AudioPipeline 正常接收、格式错误、未对齐、未启动/停止、reset、overflow、underflow，以及 accept/reset 的受控竞态。
- Session 正常握手、握手前 AUDIO、重复握手、非法状态、心跳、CONTROL 策略、正常关闭、协议错误和 Pipeline 错误。
- Netty Handler 路由、Channel 关闭清理、异步多 Session 关闭顺序、异常关闭和真实回环 Server 生命周期。

## 实际验证命令

本阶段执行并成功：

```powershell
.\gradlew.bat clean build --rerun-tasks
.\gradlew.bat :protocol:test --rerun-tasks
.\gradlew.bat :desktop-app:test --rerun-tasks
```

当前 Codex 沙箱的默认 Java 是 17，且默认 Gradle 用户目录不可写。实际验证通过 Gradle `-g <existing-gradle-user-home>` 复用本机缓存；项目仍由 Java 21 toolchain 编译。此参数是验证环境约束，不是仓库运行要求，也未写入项目配置。

## 尚未实现内容

- HandshakeResponse/通用响应、协议冻结与 Android 互操作兼容策略。
- Android 模块、Compose UI、Foreground Service、AudioPlaybackCapture 和 sender。
- UDP Discovery 及 `DISCOVERY` datagram schema。
- `DISCONNECT` reason schema 与优雅的 Wire 关闭消息。
- 心跳调度、ACK、超时检测和自动重连。
- Jitter buffer、启动预缓冲和动态延迟策略。
- JavaFX Desktop UI、配置持久化和完整结构化日志。
- JNA/WASAPI 设备枚举、Renderer 和实际播放。

## 当前风险

- 100 ms 默认 RingBuffer 是有界安全值，不代表已经满足端到端 50 ms 目标；真实 Renderer 接入后必须按设备周期和网络抖动测量调优。
- `tryLock` contention 会按设计丢弃完整输入。并发正确性已测试，但真实吞吐、竞争率和听感尚无基准数据。
- 当前没有握手响应，发送端无法区分 READY 与稍后发生的网络关闭。
- Audio decode 仍为每个包创建并复制 `byte[]`；在真实高频流量下需要测量 GC 和延迟后再决定是否优化。
- Session 状态变更通过对应 Channel 的 Netty EventLoop 串行执行；未来增加外部控制线程时必须继续投递事件，不能直接调用状态变更路径。
- 当前日志基于 JDK `System.Logger`，没有日志速率限制或结构化后端。
- 尚未进行 Android/Windows 跨设备、Wi-Fi 抖动、8 小时稳定性、真实音频播放或端到端延迟验收。

## 下一阶段建议

1. 在 Android 实现前冻结请求/响应语义，设计独立 HandshakeResponse 或通用响应，并增加跨语言 golden vectors。
2. 定义 Renderer 接口和可测试的假 Renderer，确定启动预缓冲、underflow 补静音和停止策略。
3. 基于假 Renderer 做长时间生产/消费、contention rate、GC 和目标延迟基准。
4. 测量证明 Java RingBuffer 足够稳定后，再隔离实现 JNA/WASAPI backend。
5. Desktop 播放链路稳定后再实现 Android capture/sender 和自动重连。
