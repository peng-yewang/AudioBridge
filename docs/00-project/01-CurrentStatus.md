# AudioBridge 当前状态

> 更新日期：2026-08-13
> 当前分支：`feature/android-sender-core`
> Android Sender Core final-review 基线：`develop` `e5bd6a0` 至 pre-fix `5cfe63e`
> 当前阶段：final-review fixes automated green；real-device acceptance pending

## 当前可运行范围

仓库已实现第一条 Android-to-Windows sender core 路径：Android 10+ 用户在单页
Compose UI 中手动输入 Desktop host/port，显式授予录音与 MediaProjection 同意后，
应用捕获符合 Android playback-capture 政策的播放音频，经 TCP 握手后发送固定 PCM，
Windows headless Netty receiver 将 PCM 交给严格 shared-mode WASAPI renderer。

模块边界如下：

- `common`、`protocol` 为 Java 17 platform-neutral shared modules；`protocol` 提供
  packet models 与 `ByteBuffer` `PacketCodec`；
- `protocol-netty` 与 `desktop-app` 为 Java 21；Netty adapter 委托 neutral codec；
- `android-app` 只依赖 Android-safe shared protocol，不包含 Netty、JNA、JavaFX 或
  Desktop 实现。

Android sender 固定为 PCM 48,000 Hz、双声道、signed 16-bit little-endian，正常
packet 为 20 ms / 960 sample frames / 3,840 PCM bytes / 3,875 Wire bytes。
`PacketCodec` 只负责结构、长度和 framing validation；上述 canonical cadence/format
是 sender/Desktop session policy，不能误写成所有结构合法 Wire AUDIO 的全局 codec
限制。Desktop `AudioPipeline` 在握手后只接受 `frameDuration=20` 且 PCM payload
恰好 3,840 bytes；任一不匹配由 `AudioSession` 计为 protocol error，停止 session
components 并让 handler 关闭对应 Channel，而不是把非 canonical AUDIO 写入 RingBuffer。

Android 发送 sequence 1 的六字节 HANDSHAKE request，随后等待 Desktop 单独的
15-byte `HANDSHAKE_RESPONSE`。只有 response correlation、canonical server format 与
`ACCEPTED` 全部有效才进入 STREAMING 并启动 capture；六字节 request payload 不复用为
response，ACCEPTED 前不发送 AUDIO。

## Android ownership 与 lifecycle

Foreground service 只为原子 claim 成功的有效 START 进入 `mediaProjection` foreground
mode。cold STOP、malformed command、duplicate START 不错误创建 foreground session。
Projection token 只通过当次 Intent 传递，不持久化、不重放；service 返回
`START_NOT_STICKY`，并在 capture 前注册 projection callback。Stop、projection
revocation、service destruction 与 failure 汇合到单一幂等 cleanup。

Sender state 为 `IDLE -> STARTING -> CONNECTING -> NEGOTIATING -> STREAMING`，正常
终止经 `STOPPING -> STOPPED`，活动态或 STOPPING 可因首个 terminal failure 进入
`FAILED`。只有 event 能改变状态；第一 terminal cause 保留。

Controller 接受四个 caller-owned、backing executor 两两独立的 lanes：control、
capture、sender、cleanup；另有 streaming 时默认每 250 ms 发布一次的 active metrics
publisher。四个预分配 slot 按 `FREE -> CAPTURE -> READY -> SENDER -> FREE` 转移，每槽
3,840 PCM bytes 与 3,875 Wire bytes。压力下优先 drop/reclaim oldest READY，绝不覆盖
SENDER-owned slot。short read 仅累计完整四字节 sample frame，只有完整 3,840-byte
chunk 才发布，stop 时 partial chunk 丢弃。

Socket close 与 capture stop 用于真正解除 blocking I/O；worker join 使用 bounded
windows，但若 worker 尚未退出，不提前发布最终 termination 或 reset pool。除下面明确的
capture-construction Stop 情形外，generic nonresponsive lifecycle/worker 在两个 join
window 后仍记录 cleanup failure，并在 worker 实际退出后以 `FAILED` 终止。
`SenderStatusStore` 是唯一 UI bridge。

`createCapture()` 也在 `AudioBridge-CaptureSetup` lane 执行，而不占用 control lane。
该 factory 区段使用 non-cancellable ownership handoff：Stop 或 projection revocation 可由
独立 cleanup lane 立即关闭 transport，但最终 termination 等待 factory 返回或抛出；若
resource 在 cleanup 已开始后才返回，Controller 先在 resource lock 下登记，再恰好一次
stop/close，且不会启动 capture。cleanup 会快照“正常 Stop/revocation 在 capture creation
pending 时已赢得 race”这一精确 phase；即使 factory 阻塞超过两个 worker join window，
generic join-timeout diagnostic 也不会把该决定提升为 `FAILED`。late throw 同样不覆盖先赢得
race 的正常 Stop/revocation；其他 phase 的 nonresponsive timeout 行为不变。

## 使用步骤

以下 PowerShell 使用 Android Studio 的标准 Windows SDK 位置；若 SDK 安装在其他目录，
请替换第一行。通过 call operator `&` 调用完整 `adb.exe` 路径，因此 SDK 或仓库路径包含
空格时仍能正确传参：

```powershell
$env:ANDROID_SDK_ROOT = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$env:ANDROID_HOME = $env:ANDROID_SDK_ROOT
$adb = Join-Path $env:ANDROID_SDK_ROOT 'platform-tools\adb.exe'
$apk = Join-Path (Get-Location) 'android-app\build\outputs\apk\debug\android-app-debug.apk'
```

1. 在 Windows Sound settings 中把默认 multimedia render endpoint 配置为 48,000 Hz、
   stereo shared mode；实现不会自动修改 endpoint。
2. 在仓库根目录启动 receiver：

   ```powershell
   .\gradlew.bat :desktop-app:run
   # 自定义端口示例
   .\gradlew.bat :desktop-app:run --args="30123"
   ```

   默认 TCP port 为 `28766`。
3. 确保 Android 与 PC 在同一 LAN，Windows firewall 允许对应 TCP port，取得 PC LAN
   IP。
4. 在仓库根目录构建 APK 并检查 ADB；只有 listing 中恰好一个 authorized `device`
   时才继续安装：

   ```powershell
   .\gradlew.bat :android-app:assembleDebug --rerun-tasks
   & $adb devices -l
   & $adb install -r $apk
   ```

   安装后打开 Android app，在 UI 输入 PC LAN IP/hostname 与同一 port，点 **Start**。
5. 授予 RECORD_AUDIO（Android 13+ 还会请求 notification）并批准系统投屏/
   playback-capture consent。授权 token 不会为下次启动保存。
6. 播放确认允许 playback capture 的 media。分别观察 Android 是否 STREAMING、
   Desktop 是否保持连接、是否真实 audible；任何一项都不能由另一项推断。
7. 点 app 或 foreground notification 的 **Stop**，等待 notification/service 消失。

Android capture 不是“所有系统声音”。它要求 Android 10+、source app 允许 playback
capture、usage/profile 可捕获且与 AudioBridge 处于同一 Android user profile；DRM、
secure content、work profile、device/app policy 均可能阻止 capture 或得到无可捕获音频。

## 2026-08-13 fresh automated evidence

以下命令均在 Windows PowerShell、显式
`ANDROID_HOME=C:\Users\pengy\AppData\Local\Android\Sdk` 与相同
`ANDROID_SDK_ROOT` 下执行。最终 acceptance run 结果：

| Command | Fresh result |
|---|---|
| `.\gradlew.bat clean build --rerun-tasks` | PASS，exit 0，127/127 actionable tasks executed |
| `.\gradlew.bat :protocol:test --rerun-tasks` | PASS，exit 0 |
| `.\gradlew.bat :protocol-netty:test --rerun-tasks` | PASS，exit 0 |
| `.\gradlew.bat :desktop-app:test --rerun-tasks` | PASS，exit 0 |
| `.\gradlew.bat :android-app:testDebugUnitTest --rerun-tasks` | PASS，exit 0 |
| `.\gradlew.bat :android-app:testReleaseUnitTest --rerun-tasks` | PASS，exit 0 |
| `.\gradlew.bat :android-app:assembleDebug --rerun-tasks` | PASS，exit 0 |
| `.\gradlew.bat :android-app:lintDebug` | PASS，exit 0；0 errors / 4 warnings |
| `git diff --check` | PASS，exit 0；仅 LF-to-CRLF working-copy warnings，无 whitespace error |

Literal XML totals（在各独立 test task 完成后，逐个最新 `TEST-*.xml` 的
`testsuite` attributes 求和；非 Gradle console 估算）：

| Task | Suites | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|---:|
| `protocol:test` | 2 | 19 | 0 | 0 | 0 |
| `protocol-netty:test` | 1 | 9 | 0 | 0 | 0 |
| `desktop-app:test` | 27 | 205 | 0 | 0 | 0 |
| `android-app:testDebugUnitTest` | 12 | 103 | 0 | 0 | 0 |
| `android-app:testReleaseUnitTest` | 12 | 103 | 0 | 0 | 0 |

Debug APK：

- path：`android-app\build\outputs\apk\debug\android-app-debug.apk`
- size：28,961,760 bytes
- SHA-256：`120492d2916a973ab8d99c74f7abe08a750c36824aa28e6c2ee2b60781c3b075`

先前 aggregate fresh run 曾 exit 1：`:android-app:testReleaseUnitTest` 100 tests 中
`TcpSenderTransportTest.waitsForFragmentedCorrelatedAcceptanceBeforeSendingExactAudioFrames`
1 failure，loopback server helper 在等第二个 AUDIO 时得到 EOF。Final-review regression
现已证明 root cause 位于 test helper：旧 `readPacket(InputStream)` 每次调用都新建 decode
buffer；若一个 socket read 同时取到两个 complete AUDIO frames，第一次 decode 返回后会
丢弃 buffer 中第二个 frame，下一次 helper call 只能等到 socket close 后得到 EOF。
现在每个 loopback connection 只创建一个 test-only `PacketReader`，在返回一个 packet 前
`compact()` 并保留 trailing bytes。production `TcpSenderTransport` 未修改。deterministic
coalesced-frame test、完整 transport suite debug 连续 5 轮与 release 连续 3 轮均通过；
因此该历史 EOF 不再列为 unexplained/flaky acceptance warning。

## Device / manual evidence

fresh `adb devices -l` exit 0；实际 device listing 只有：

```text
List of devices attached
```

因此 authorized device 数量为 0。按验收规则未执行 `adb install -r`，也未执行或声称：

- projection consent / denial；
- capturable media 与 real Android playback capture；
- Android-to-Desktop real LAN/TCP session；
- Desktop STREAMING、真实 WASAPI output 或 audible listening quality；
- 当前 endpoint 的 device-run acceptance/rejection；
- Stop、network loss、projection revocation 等 negative paths；
- `adb shell dumpsys activity services io.audiobridge.androidapp` 的真机 teardown。

这些仍是明确 real-device acceptance blocker，复现命令与判定标准见
`docs/04-android/02-AndroidDeviceVerification.md`。

## Windows endpoint 与 latency 状态

Production WASAPI 仍是 strict 48,000 Hz stereo shared-mode default
`eRender/eMultimedia` endpoint，无 resampler、auto-convert、fallback 或 retry。已知
endpoint format 可能漂移；44.1 kHz 或其他不兼容状态可在 startup 被拒绝并使 Desktop
返回 `SERVER_ERROR`，不能据此声称任意 Windows 音频配置都可用。本 Task 10 未安排
opt-in native suite，因此历史 endpoint rejection 不冒充本轮 device evidence。

Desktop stable prebuffer 固定 60 ms，且尚无 Android-to-Windows latency 测量，因此
当前不能声称达到 end-to-end latency below 50 ms。

## 已知风险与 remaining MVP

- Task 8 deferred Minor：`TcpConnected`/NEGOTIATING 在单体
  `connectAndNegotiate()` 返回前发布，因此 visible state 可能覆盖仍在进行的 TCP
  connect。
- Task 8 deferred Minor：capture zero read 使用 `Thread.yield()` 后重试，设备持续返回
  zero 时可能 busy poll。
- UDP Discovery、automatic reconnect、heartbeat timeout/ACK、`DISCONNECT` 未实现；
  当前只支持 manual IP/hostname。
- JavaFX、device picker/hot switch、host/port 配置持久化未实现。
- Desktop endpoint retry/fallback、resampling/format conversion 未实现。
- 无 authorized device；real-device consent、capturable media、audible output、negative
  paths、service teardown 与端到端 latency 未验证，仍是 acceptance blocker。
- 历史 loopback EOF 已定位并修复在 test-only sticky-frame reader；production transport
  未因测试夹具缺陷改变。fresh final-fix matrix 与新 XML totals 见本节最终更新。
- Protocol v1 仍为 draft；完整互操作、版本演进与安全/Internet transport 不在本阶段。
