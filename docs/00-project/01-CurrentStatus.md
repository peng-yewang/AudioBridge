# AudioBridge 当前状态

> 更新日期：2026-08-03
> 当前分支：`feature/wasapi-output`
> M8 基线：提交 `4fc1ac7d77b77bab0db78d7eacfcfc111eb16189`
> final-fix 起点：提交 `5bdf47e407ab5422959cdd3c2f61bb8fa9b2e652`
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
  client、render/stop events、唯一 endpoint-sized renderer fill array 与 MMCSS `Audio`
  registration；其他线程只能 signal stop event。
- `JnaWasapiStream` 不再保留第二个 PCM scratch array；open 阶段缓存 COM/Kernel32
  function、完整参数容器、raw by-reference storage pointer、可复用返回 pointer view 与
  合法 frame 的 boxed argument。
- endpoint buffer 超过 48000 frames/一秒时 startup 明确失败，以限制 eager frame cache；
  `Activate` 或 `GetService` 成功后若 wrapper/cache 构造失败，会显式 release 新获得的
  interface。
- acquisition 依次为 COM、events、enumerator、default endpoint、
  `IAudioClient3`、`IAudioRenderClient`、`Win32WaitSet` native HANDLE-array memory、
  MMCSS；关闭先 stop 已启动 client，再按 MMCSS、wait-set memory、render client、
  audio client、endpoint、enumerator、stop event、render event、COM 的逆序释放。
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

## 2026-08-03 residual review closure

- `IMMDevice.Activate` 返回 raw `IAudioClient3` pointer 后，wrapper 的 eager binding/
  cache 构造若失败，会立即 release 该 raw reference；release failure 作为 suppressed
  failure 保留。
- allocation regression 不再在 `awaitEvent()` 返回后推算 wait 次数，而是在真实
  `WaitForMultipleObjects` `Function.invokeInt` 边界计数。measured wait、padding、
  GetBuffer 与 ReleaseBuffer 均必须各自精确等于 40000。
- `Win32WaitSet` 拥有的 native HANDLE-array memory 已纳入 acquisition/reverse-cleanup
  合同和文档。
- `WaitForMultipleObjects` 使用固定 1 秒超时；正常 timeout 在 stream 内继续等待，
  `SetEvent` 失败时 renderer 会在下一次 timeout 观察到预先记录的 stop request，确保
  termination 有界完成并保留 signal failure。
- `GetBuffer` 成功后若 native pointer 校验或 PCM copy 失败，`ReleaseBuffer` 强制使用
  `AUDCLNT_BUFFERFLAGS_SILENT`，避免提交未定义或部分写入的音频；release failure 仍作为
  suppressed failure 保留。
- 新增 `Win32WaitSetTest`、`JnaWasapiStreamFailureTest`，并把 renderer stop-signal
  regression 改为只调用一次 `stop()`；覆盖 finite wait、`SetEvent` failure 后有界退出与
  invalid native buffer 的 silent release。

本轮 fresh 验证结果：

| Command | Result |
|---|---|
| `.\gradlew.bat clean build --rerun-tasks` | PASS，exit 0，`BUILD SUCCESSFUL` |
| `.\gradlew.bat :protocol:test --rerun-tasks` | PASS，28/28 |
| `.\gradlew.bat :desktop-app:test --rerun-tasks` | PASS，201/201，27 suites，0 skipped |
| `.\gradlew.bat :desktop-app:wasapiIntegrationTest --rerun-tasks` | **FAIL**，2/2 tests 均在 native write 前由 `GetSharedModeEnginePeriod` 返回 HRESULT `0x88890008`；0 skipped |
| `.\gradlew.bat ':desktop-app:desktopExtendedTest' '-Daudiobridge.extendedDurationMinutes=1' '--rerun-tasks'` | PASS，elapsed 60007 ms |

allocation fresh measurement 仍为 production 552 bytes/cycle、匹配 public-JNA
baseline 552 bytes/cycle、raw baseline 432 bytes/cycle、project delta 0 bytes/cycle；
40,000 个 measured cycle 的 native wait/三个 COM service call 数量全部精确匹配。
一分钟 simulated profile 本轮观测 `pcm.rendered.bytes=7374720`、114 次
underflow/rebuffer、JVM heap delta 0、JVM thread delta 0。

## 2026-08-03 endpoint format root-cause diagnosis

`0x88890008` 已确认是 endpoint format 状态导致，而不是 `WAVEFORMATEX` layout、
COM vtable slot 或 `GetSharedModeEnginePeriod` 参数错误：

- endpoint mix 为 48000 Hz / 2ch / 32-bit float 时，固定 48000 Hz / 2ch /
  16-bit PCM 的 `IsFormatSupported` 返回 `S_OK`，requested/mix period query 均返回
  `S_OK`，严格 silence/tone native tests 2/2 通过；观测 period 480 frames、buffer
  1056 frames、tone 48000 bytes 全部确认写入。
- 连续五轮严格 native tests 的实际结果为前三轮通过、后两轮失败。失败后立即探测到
  endpoint mix 已切换为 44100 Hz / 2ch / 32-bit float；固定 48000 Hz 请求返回
  `S_FALSE`，closest match 为 44100 Hz mix format，requested period query 随后返回
  `AUDCLNT_E_UNSUPPORTED_FORMAT (0x88890008)`，mix period query 仍为 `S_OK`。

这符合 Microsoft 对 WASAPI shared-mode 的约束：audio engine 通常只对与 mix format
采样率和声道数相同的 client format 提供有限 sample representation conversion。
`WasapiEndpointFormatDiagnosticTest` 现在会在 opt-in native suite 中报告 requested、mix、
closest format 和两种 period query 结果。

当前分支继续保持 strict 48000 Hz direct path，不自动重试、不修改系统 endpoint、也不
隐藏启用 sample-rate conversion。实际播放要求 Windows 默认 render endpoint 的 shared
format 为 48000 Hz / stereo；44.1 kHz 等 endpoint 兼容属于后续独立设计范围。

加入诊断后的 fresh 结果为：`clean build` PASS、protocol 28/28 PASS、desktop 198/198
PASS；opt-in native suite 共 3 tests，capability diagnostic 1 PASS，strict silence/tone
2 FAIL，失败仍为 requested period 的 `0x88890008`，0 skipped。

## 2026-07-30 final-fix 验证

本轮在 Windows PowerShell 中实际执行：

| Command | Result |
|---|---|
| focused lifecycle/binding/allocation tests（含 `WasapiRenderAllocationTest`、`WasapiAudioRendererTest`、`SimulatedAudioRendererLifecycleTest`） | PASS，exit 0 |
| `.\gradlew.bat clean build --rerun-tasks` | PASS，exit 0，`BUILD SUCCESSFUL` |
| `.\gradlew.bat :protocol:test --rerun-tasks` | PASS，exit 0 |
| `.\gradlew.bat :desktop-app:test --rerun-tasks` | PASS，exit 0 |
| `.\gradlew.bat :desktop-app:wasapiIntegrationTest --rerun-tasks` | **FAIL**，exit 1；2/2 tests 在 native write 前失败，0 skipped |
| `.\gradlew.bat ':desktop-app:desktopExtendedTest' '-Daudiobridge.extendedDurationMinutes=1' '--rerun-tasks'` | PASS，exit 0，elapsed 60000 ms |

fresh XML totals：

| Task | Suites | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|---:|
| `protocol:test` | 3 | 28 | 0 | 0 | 0 |
| `desktop-app:test` | 25 | 196 | 0 | 0 | 0 |
| `desktop-app:wasapiIntegrationTest` | 1 | 2 | 2 | 0 | 0 |
| `desktop-app:desktopExtendedTest` | 1 | 1 | 0 | 0 | 0 |

allocation regression 在 renderer thread 先 warm 20000 个 cycle，再测量 40000 个
完整 event service pass。Java 21.0.11/JNA 5.19.1 的 fresh 结果：production 与匹配的
public-JNA baseline 都是 22080000 bytes（552 bytes/cycle），raw baseline 是
17280000 bytes（432 bytes/cycle），project delta 为 0。COM pass residual 为
88 bytes/cycle；cached `WaitForMultipleObjects` residual 为 32 bytes/cycle；合计
public-JNA residual 为 120 bytes/cycle。旧 Kernel32 dynamic proxy wait 在记录的运行中为
593–659 bytes/call。该测试使用 fake COM callback 与真实 signaled Windows event；它不
覆盖 native heap allocation，也不把当前 endpoint blocker 误报为真实 device success。

一分钟扩展 profile 本轮观测 `pcm.rendered.bytes=7367040`、179 次
underflow/rebuffer、JVM thread delta 0；这是 simulated stability evidence。

## 2026-07-29 Task 7 fresh 验证（历史基线）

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

一分钟扩展 profile 的额外观测包括 `elapsed.ms=60000`、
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
silent flag 与 renderer fill-array identity；但 fresh native 仍在 verifier 的 write 前被当前 endpoint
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
- supported public JNA 5.19.1 仍有量化的 120-byte/event Java heap residual；升级
  JNA 时必须重跑 allocation regression。当前测量不覆盖 native heap。
- Protocol v1 仍为 draft，完整互操作与演进策略尚未冻结。

## 下一里程碑建议

下一步优先实现 Android system playback capture 与 TCP transport，使现有 Desktop
Session/WASAPI 路径具备真实输入；随后在兼容 endpoint 上测量 device period、buffer、
underflow/glitch 与 Android-to-Windows end-to-end latency，并据结果调低 prebuffer/
RingBuffer。JavaFX 不是下一优先项。
