# AudioBridge 当前状态

> 更新日期：2026-07-28
> 当前分支：`feature/simulated-renderer`
> 合入前基线：`develop` 提交 `511c66d`
> 最终验证实现基线：`6e986b2`
> 当前阶段：M6 Simulated Renderer 与有界稳定性验证

## 已完成内容

- Gradle 多模块骨架：`common`、`protocol`、`desktop-app`，使用 Java 21
  toolchain 与 Gradle 8.14 wrapper。
- 24 字节协议 Header，以及 `HANDSHAKE`、`AUDIO`、`HEARTBEAT`、`CONTROL`
  四种消息模型、对称 codec、TCP 半包/粘包与非法长度校验。
- Headless Desktop Netty Server、`ChannelId -> AudioSession` 管理和显式事件
  驱动状态机。
- 固定格式握手 gate：PCM 48000 Hz、双声道、signed 16-bit little-endian。
- 固定容量、sample-frame 对齐、非等待 `tryLock` 的 SPSC PCM RingBuffer；
  overflow 丢弃最旧完整帧，竞争丢弃完整写入并记录指标。
- 与 Netty、JavaFX、JNA、WASAPI 解耦的 `AudioPipeline`。
- 每个成功握手的 Session 拥有一个专用 `SimulatedAudioRenderer` 线程。
- 默认 10 ms 渲染周期、60 ms 启动/恢复预缓冲、underflow 补静音和稳定模式
  重新预缓冲。
- 绝对单调时钟 deadline、错过完整周期后重新锚定、无 burst catch-up；可注入
  jitter 仅影响等待时间。
- 非阻塞、幂等的 Renderer stop 和异步 termination；SessionManager 聚合
  Channel close 与 Renderer termination，并让并发关闭共享同一个 completion。
- `closeAll()` 建立终止 admission fence：已获准的 `open()` 必须在关闭快照前
  发布，栅栏后的新 Session 明确拒绝并 best-effort 关闭 Channel。
- EventLoop 拒绝任务时同步进入 fail-safe 清理；并发 shutdown/Renderer failure
  作为同一 Managed Session 的共享 participant 汇聚并保留确定的异常结果。
- 默认确定性并发档和独立 `extended` 实时时钟稳定性档，均使用有界数据结构。

本阶段没有修改 Wire 字段、消息类型或协议版本。

## Session 与 Renderer 生命周期

Session 状态保持为：

```text
CONNECTED -> NEGOTIATING -> READY -> STREAMING
      |           |           |          |
      +-----------+-----------+----------+-> CLOSING -> CLOSED
                  protocol/pipeline error -----------> FAILED
```

- `channelActive` 创建 `CONNECTED` Session。
- 首个合法 `HANDSHAKE` 经过 `NEGOTIATING` 后进入 `READY`，启动 Pipeline 与
  Renderer；重复握手、握手前 AUDIO、格式不兼容均明确拒绝。
- 首个合法 AUDIO 触发 `READY -> STREAMING`。
- 正常关闭保持 `CLOSED`；协议、Pipeline 或 Renderer 错误保持 `FAILED`。
- Renderer 线程错误会投递回所属 Channel EventLoop，再失败并关闭 Session；
  Renderer 线程不直接修改 Session 状态。
- Pipeline stop 与 Renderer stop 都是幂等的。EventLoop 只发出停止信号，不
  `join`、不等待 termination，也不调用音频设备。
- 每个 Managed Session 只有一个共享 shutdown completion。并发 `closeAll()`
  和 `channelInactive` 竞态只由一个路径拥有实际关闭动作；最终 completion
  同时观察 Channel close 与 Renderer termination，并保留 stop/close/termination
  异常。
- 首次 `closeAll()` 永久关闭 Session admission。已经进入 admission 临界区的
  `open()` 会在关闭快照前完成发布；后续 `open()` 被拒绝，避免终止快照遗漏会话。
- EventLoop 拒绝 close 或 Renderer-failure 投递时，不等待重试而在调用线程执行
  同一幂等清理路径。每个已接受的失败/关闭尝试先注册为共享 shutdown participant，
  participant 与 Channel/Renderer 边界均完成后才发布最终结果。

## PCM 与 Renderer 参数

当前固定 PCM 的 sample frame 为四字节。默认有界参数如下：

| 项目 | Frames | Bytes | 时间 |
|---|---:|---:|---:|
| Renderer period | 480 | 1920 | 10 ms |
| Startup/rebuffer threshold | 2880 | 11520 | 60 ms |
| RingBuffer capacity | 4800 | 19200 | 100 ms |

Renderer 在预缓冲时不消费 PCM，向输出发送完整静音周期。进入运行态后每周期
请求 1920 字节；短读时只由 Renderer 将缺失后缀补零。稳定模式在 underflow
后重新进入预缓冲。Pipeline/RingBuffer 从不自行生成静音。

`PcmRenderCycle` 构造时只分配一个 period `byte[]` 并循环复用；正常
RingBuffer/Pipeline/Renderer 热路径不创建临时 PCM 数组。当前
`DiscardingPcmOutput` 只消费数据，不播放声音；`PcmOutput` 是未来 WASAPI
backend 的隔离边界。

Renderer 使用绝对 `System.nanoTime()` deadline：按时完成时只推进一个固定
周期；晚到至少一个完整周期时重锚到 `now + period`，不会集中补跑多个周期。
非负 jitter 只叠加到等待 deadline，不改变 nominal cadence、周期字节数或 PCM
读取量。

## 指标

Renderer 指标包括：状态、线程存活、render/prebuffer 周期数、请求/读取/静音
字节、underflow/rebuffer 次数、deadline miss 与最大 lateness、当前/最小/最大/
平均缓冲量、启动/停止时间和失败原因。

Session 指标组合 Session 状态/活动/错误计数、Pipeline/RingBuffer 快照与
Renderer 快照。RingBuffer 继续报告容量、占用、写入/读取、overflow、overflow
丢弃、contention 丢弃、underflow 和高水位。

## 当前可运行状态

Desktop 仍是无 UI 的 Netty receiver：

```powershell
.\gradlew.bat :desktop-app:run
.\gradlew.bat :desktop-app:run --args="30123"
```

启动后可监听端口、校验握手、创建 Session、接收并缓冲合法 PCM，并由每个合法
Session 的 Renderer 按真实 10 ms cadence 消费 PCM、补静音后写入
`DiscardingPcmOutput`。因此当前已验证接收与渲染调度，但没有真实声卡输出。

JavaFX、JNA 和 WASAPI 仍不是当前运行时依赖。

## 测试档与本轮结果

默认测试排除 `extended` tag；独立任务只运行该 tag。默认档中的
`SimulatedRendererExtendedTest` XML 仅包含两个快速规则测试（内存增长判断与
超大 duration deadline 算法），一分钟实时时钟方法既未运行，也未以 skip
计入默认结果。

| Task | Suites | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|---:|
| `protocol:test` | 2 | 14 | 0 | 0 | 0 |
| `desktop-app:test`（默认确定性档） | 16 | 105 | 0 | 0 | 0 |
| **默认合计** | **18** | **119** | **0** | **0** | **0** |
| `desktopExtendedTest`（1 分钟） | 1 | 1 | 0 | 0 | 0 |

默认确定性 Renderer 并发档让一个真实 Renderer 线程与一个 producer 同阶段
并发，处理超过 100000 个带 frameId/checksum 的 PCM frame；验证不出现半帧、
撕裂、重复或倒序，并将允许的 frameId 缺口与 overflow/contention/final-buffer
指标逐字节核对。该档使用注入时钟与同步原语，不依赖估算式 wall-clock sleep。

Extended 档使用生产 `System.nanoTime`、生产 parking 策略、真实 producer cadence
和 seeded 0..500000 ns 等待 jitter。本次 fresh 一分钟单机观测为：

```text
renderer-benchmark
elapsed.ms=60015
pcm.rendered.bytes=7384320
pcm.read.bytes=7094400
pcm.silence.bytes=289920
renderer.underflow.count=147
renderer.rebuffer.count=147
ring.overflow.count=2051
ring.overflow.dropped.bytes=3937920
ring.contention.dropped.bytes=472320
buffer.bytes.min.mean.max=1920/17106.27/19200
jvm.heap.delta.bytes=1048576
jvm.heap.samples.bytes=15526080,16574656,16574656,16574656,16574656,16574656,16574656,16574656,16574656,16574656,16574656,16574656
jvm.threads.delta=0
```

缓冲最大观测值没有超过固定 19200 字节容量，输出缺口由 RingBuffer 丢弃字节与
最终占用共同核对。测试清理还通过 termination future、`threadAlive == false` 和测试 JVM
内按精确线程名查找，确认对应 `audiobridge-render-*` 线程不再存活；不能把独立
PowerShell 进程描述成可枚举 Java 线程名。

以上只是一分钟、单主机、模拟输出观测，不是长期内存安全、真实播放质量或
端到端低延迟的证明。

## 实际验证命令

本轮在 Windows PowerShell 中 fresh 执行并成功：

```powershell
.\gradlew.bat clean build --rerun-tasks
.\gradlew.bat :protocol:test --rerun-tasks
.\gradlew.bat :desktop-app:test --rerun-tasks
.\gradlew.bat :desktop-app:desktopExtendedTest "-Daudiobridge.extendedDurationMinutes=1" --rerun-tasks
git diff --check
```

PowerShell 对 Gradle native `-D` 参数需使用上面的引号形式，否则可能将参数误解
为任务名。Gradle 分别报告 21 s、8 s、14 s 和 1 min 8 s；extended 命令的工具
墙钟输出为 70 s。`git diff --check` 通过。

完整 `develop...HEAD` 差异审计确认：仅 `desktop-app` Renderer/Session/Pipeline/
测试、独立 extended Gradle task，以及 M6 设计/计划/状态文档发生变化；没有新增
第三方依赖，没有敏感本机绝对路径进入本阶段 tracked 修改。

## 临时握手方案与协议状态

当前没有 Wire ACK：`HANDSHAKE` 仍只表示 Android -> Desktop 请求，成功后
Desktop 仅在本地进入 `READY`，失败时记录原因并关闭 Channel。

这是临时方案。AudioBridge Protocol v1 尚未冻结；Android 端实现前必须设计
独立 `HandshakeResponse` 或通用响应消息，并同步协议文档、Encoder、Decoder、
兼容说明与往返测试。未来不得复用现有六字节 Handshake 请求载荷表达响应。

## 尚未实现内容

- HandshakeResponse/通用响应、Protocol v1 冻结与 Android 互操作策略。
- JNA/WASAPI 设备枚举、真实 `PcmOutput` backend、实际声卡播放与听测。
- JavaFX Desktop UI、设备/配置选择与配置持久化。
- Android 模块、Compose UI、Foreground Service、AudioPlaybackCapture 和 sender。
- UDP Discovery 与 `DISCOVERY` datagram schema。
- `DISCONNECT` reason schema 与优雅 Wire 关闭消息。
- 心跳调度、ACK、超时检测和自动重连。
- 真实 Android/Windows 跨设备链路和端到端延迟验收。

## 当前风险

- 60 ms 稳定预缓冲与 100 ms 安全容量是当前模拟阶段参数，不代表已满足低于
  50 ms 的端到端目标；WASAPI 与真实网络接入后必须联合测量并调优。
- 一分钟档观测到 overflow、contention drop 和 underflow/rebuffer，虽然所有
  缺口均有指标且容量有界，但不同主机与长期运行的比例仍未知。
- 当前 sink 丢弃音频，尚未验证设备 period、exclusive/shared mode、声卡 glitch、
  时钟漂移、听感或真实延迟。
- decode 仍为每个包创建并复制 `byte[]`；真实高频流量下的 GC/延迟尚未测量。
- Session 状态依赖 Channel EventLoop 串行化；未来外部控制线程必须继续投递事件，
  不能直接修改 Session 状态。
- 当前没有 HandshakeResponse，发送端无法区分 READY 与稍后发生的关闭。
- 注入式 Renderer factory 若在 Session 发布前错误地以 `null` 调用
  `failureListener`，当前非阻塞 fail-safe 路径可能抛出 NPE 并遗留未接管资源；
  生产 `SimulatedAudioRenderer` 始终报告非空 `Throwable`。后续应在 factory
  边界统一规范化该输入并增加回归测试。
- 尚未进行 8 小时稳定性或真实 Android/Wi-Fi 抖动验收。

## 下一阶段建议

1. 在 Android 实现前冻结请求/响应语义，设计独立 HandshakeResponse/通用响应，
   并加入跨语言 golden vectors。
2. 以 `PcmOutput` 边界隔离实现 WASAPI/JNA backend，先建立设备 fake 和生命周期/
   格式/错误测试，再接真实设备。
3. 在真实 Windows 设备上测量 device period、buffer occupancy、underflow、glitch、
   GC 与输出延迟，并据数据调整 10/60/100 ms 参数。
4. 完成真实播放与听测后，再实现 JavaFX 设备选择与配置。
5. Desktop 播放链路稳定后再实现 Android capture/sender、UDP Discovery 与自动重连。
