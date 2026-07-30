# AudioBridge 当前状态

> 更新日期：2026-07-29
> 当前分支：`feature/wasapi-output`
> M8 基线：提交 `4fc1ac7d77b77bab0db78d7eacfcfc111eb16189`
> 本轮验证 HEAD（文档提交前）：`9a8c5285191486bec2bec88299e7747c5bd938c6`
> 当前阶段：M8 Windows WASAPI Output 实现、生产接线、文档同步与 fresh 验证

## 当前可运行状态

Desktop 当前是可启动的 headless Netty TCP receiver，默认监听 28766，支持
Session 生命周期、异步握手响应、固定容量 PCM RingBuffer，以及生产 WASAPI
输出。启动 server 本身不会打开声卡；每个 Channel 在合法首个握手后才启动独立
`audiobridge-wasapi-*` renderer thread，并由该线程打开 endpoint。

公开的 `ApplicationContext` 生产组合使用
`WasapiAudioRendererFactory + JnaWasapiStreamFactory`。普通测试显式注入 fake、
controllable 或 simulated renderer；低层 `SessionManager()` 默认仍是
`SimulatedAudioRenderer + DiscardingPcmOutput`，不代表公开生产入口。
`PcmOutput`/`DiscardingPcmOutput` 只属于模拟路径，生产 WASAPI 不经过它们。

## 已实现的 Windows 输出合同

- Windows 10+、Java 21、JNA/JNA Platform 5.19.1。
- 默认 `eRender` / `eMultimedia` endpoint。
- shared、event-driven `IAudioClient3`，使用 endpoint default shared engine
  period 与 `AUDCLNT_STREAMFLAGS_EVENTCALLBACK`。
- 唯一格式为 PCM 48000 Hz、双声道、signed 16-bit little-endian；无转换或
  resampler。
- renderer thread 独占 COM apartment、enumerator/device/audio client/render
  client、render/stop events、endpoint-sized scratch buffer 与 MMCSS `Audio`
  registration；其他线程只能 signal stop event。
- acquisition 依次为 COM、events、enumerator、default endpoint、
  `IAudioClient3`、`IAudioRenderClient`、MMCSS；关闭先 stop 已启动 client，再按
  MMCSS、render client、audio client、endpoint、enumerator、stop event、render
  event、COM 的逆序释放。
- Pipeline RingBuffer 固定 19200 bytes/100 ms；stable prebuffer 固定
  2880 frames/11520 bytes/60 ms，underflow 后重新 prebuffer。

## 握手、失败与线程边界

合法握手开始后 Session 保持 `NEGOTIATING`。只有 renderer thread 成功执行 native
`IAudioClient.Start` 后 readiness 才成功；completion 由
`AudioChannelHandler` 交回 Channel EventLoop，然后 Session 进入 `READY` 并发送
`ACCEPTED`。因此 `ACCEPTED` 不是单纯的格式接受，而是 native start 已提交。

native open/prime/start 失败属于 startup failure：Session 进入 `FAILED`，发送
`SERVER_ERROR`，response write 完成后关闭。已经 `ACCEPTED` 后的 wait/padding/write
等 native failure 属于 runtime Pipeline failure：`SessionManager` 将 callback handoff
到 owning EventLoop，Session 保持 `FAILED`，移除 Session 并关闭 Channel，不再发送
第二个握手响应。网络代码不调用 native audio API，也不等待 renderer termination。

renderer `stop()` 幂等且异步；只有 application/server shutdown boundary 等待 Channel
close 与 renderer termination 的聚合 completion。fake/native tests 以 bounded future、
join、metrics 和 JVM named-thread enumeration 检查 `audiobridge-wasapi-*`；模拟 profile
对应检查 `audiobridge-render-*`。unit/native evidence 支持本实现拥有的 COM/interface/
handle 清理路径，但不构成 OS-wide leak proof。

## 2026-07-29 fresh 验证

以下命令在 Windows PowerShell 中由 Task 7 本轮实际执行：

| Command | Result |
|---|---|
| `.\gradlew.bat clean build --rerun-tasks` | PASS，exit 0，`BUILD SUCCESSFUL` |
| `.\gradlew.bat :protocol:test --rerun-tasks` | PASS，exit 0 |
| `.\gradlew.bat :desktop-app:test --rerun-tasks` | PASS，exit 0 |
| `.\gradlew.bat :desktop-app:wasapiIntegrationTest --rerun-tasks` | **FAIL**，exit 1；2/2 tests 在 native write 前失败 |
| `.\gradlew.bat ':desktop-app:desktopExtendedTest' '-Daudiobridge.extendedDurationMinutes=1' '--rerun-tasks'` | PASS，exit 0，实际 profile elapsed 60000 ms |

brief 中未给 `-D...` 加引号的 PowerShell 形式首次被参数解析为不存在的 task
`.extendedDurationMinutes=1`，exit 1，未执行测试；对同一 Gradle system property
参数加引号后按 1 分钟配置实际运行并通过。这是命令行解析问题，不是 profile failure。

从上述各 task 最新 `build/test-results/<task>/TEST-*.xml` 的 `testsuite` attributes
逐个读取所得 literal totals：

| Task | Suites | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|---:|
| `protocol:test` | 3 | 28 | 0 | 0 | 0 |
| `desktop-app:test` | 24 | 194 | 0 | 0 | 0 |
| `desktop-app:wasapiIntegrationTest` | 1 | 2 | 2 | 0 | 0 |
| `desktop-app:desktopExtendedTest` | 1 | 1 | 0 | 0 | 0 |

一分种扩展 profile 的额外观测包括 `elapsed.ms=60000`、
`pcm.rendered.bytes=7401600`、222 次 underflow/rebuffer、JVM thread delta 0；这是
simulated stability evidence，不是 native 或端到端 latency evidence。

## 本轮 native endpoint 结果

本轮最终 native 命令的两个 test 都以同一错误失败：

```text
IAudioClient3.GetSharedModeEnginePeriod failed with HRESULT 0x88890008
```

错误发生在 `JnaWasapiStreamFactory.open`、任何 tracker/native `write` 之前。0 test
被 skip；实现没有 fallback、retry、auto-convert 或放宽固定 wire/PCM 格式。因此本轮
没有可记录的真实 device period/buffer frames，也没有 exact tone 到真实 native write 的
成功证据。

历史上该默认 endpoint 曾临时兼容并使旧的较弱 tone tracker 2/2 通过，观测到
`periodFrames=480`、`bufferFrames=1056`。这些数值只说明当时 endpoint 状态，不能作为
本轮结果，也不能证明后来加入的 exact verifier 已穿过真实 device。新的 exact verifier
已有 4/4 deterministic device-independent tests 验证 exact ordered tone、zero suffix、
silent flag 与 scratch identity；但 fresh native 仍在 verifier 的 write 前被当前 endpoint
状态阻塞。

独立 headless process probe 使用随机端口 54517 和 production composition 启动 server，
发送 canonical 合法握手；当前 endpoint failure 得到 39-byte `SERVER_ERROR`（status 3）
后 Channel EOF。显式 shutdown 后新增 Java/JShell process 为 0，该端口 listener 为 0。
这同时证明当前环境下 failure response/close 可运行，但不等价于 native playback 成功。

## 尚未实现与已知风险

- Android capture/sending 与 LAN 真实音频链路尚未实现。
- UDP Discovery、automatic reconnection、heartbeat ACK/timeout、`DISCONNECT` 尚未实现。
- JavaFX、device picker、default-device hot switch、配置持久化尚未实现。
- endpoint retry/fallback、exclusive mode、resampler/format conversion 尚未实现。
- 当前默认 endpoint 能力会漂移；严格 48000/2/s16LE 可能得到 `0x88890008`，当前无
  recovery policy。
- stable prebuffer 已有 60 ms，且尚无 Android-to-Windows 测量；不能声称 end-to-end
  latency 低于 50 ms。
- native tests 覆盖当前一台机器/当前默认 endpoint 的瞬时状态，不覆盖多设备、长期
  glitch/listening quality 或 OS-wide leak。
- Protocol v1 仍为 draft，完整互操作与演进策略尚未冻结。

## 下一里程碑建议

下一步优先实现 Android system playback capture 与 TCP transport，使现有 Desktop
Session/WASAPI 路径具备真实输入；随后在兼容 endpoint 上测量 device period、buffer、
underflow/glitch 与 Android-to-Windows end-to-end latency，并据结果调低 prebuffer/
RingBuffer。JavaFX 不是下一优先项。
