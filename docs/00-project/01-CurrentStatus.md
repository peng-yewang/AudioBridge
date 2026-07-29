# AudioBridge 当前状态

> 更新日期：2026-07-28
> 当前分支：`feature/handshake-response`
> 合入前基线：`develop` 提交 `b3cadd5`（`feat(desktop): add simulated PCM renderer and session lifecycle (#2)`）
> 最终验证范围：`develop...feature/handshake-response` 当前 HEAD
> 当前阶段：M7 Handshake Response 合同、Desktop 发送路径与 fresh 验证

## 已实现的握手响应合同

协议当前有五种已实现的 packet model：`HANDSHAKE`、`HANDSHAKE_RESPONSE`、`AUDIO`、`HEARTBEAT`、`CONTROL`。`HANDSHAKE_RESPONSE` 为 Desktop-to-Android 的 `0x07`，wire version 为 `1`，payload 固定 15 bytes，完整 frame 固定 39 bytes：

```text
requestSequence:u64 | status:u8 | serverSampleRate:i32 | serverChannels:u8 | serverBitDepth:u8
```

响应的固定 server format 为 PCM 48000 Hz、双声道、16-bit。状态值和处理策略为：

| Value | Status | Desktop policy |
|---:|---|---|
| `0x00` | `ACCEPTED` | 进入 `READY`，保持 channel 打开；Android 才可发送 AUDIO。 |
| `0x01` | `UNSUPPORTED_AUDIO_FORMAT` | 先写响应，再关闭 channel。 |
| `0x02` | `INVALID_STATE` | 先写响应，再关闭 channel。 |
| `0x03` | `SERVER_ERROR` | 先写响应，再关闭 channel。 |

只有已解码的 version-1 `HANDSHAKE` 到达 Desktop session policy 后才会生成响应。malformed packet、未知/不支持的 wire version 或 decoder 阶段错误不响应，直接关闭。失败响应的 close 在 response write 完成后执行；write 不能同步启动时也走 close 清理。

`protocol/src/test/resources/golden/handshake-v1.properties` 保存请求和四种响应的 canonical bytes。`HandshakeGoldenVectorTest` fresh 通过，确认 encoder byte-for-byte 生成这些 vectors，decoder 将其还原为相同字段；`HANDSHAKE_RESPONSE` header 为 `AB55 0107`，payload length 为 `0000000F`，并保留请求 sequence。

## Desktop 状态与已验证边界

Desktop Netty receiver 继续创建并管理 `AudioSession`，有效 handshake 的决定由 session manager 返回给 handler；handler 在 Channel EventLoop 写 `HANDSHAKE_RESPONSE`。网络代码不直接调用 native audio API。成功握手仍启动既有 Pipeline/Simulated Renderer；当前 `PcmOutput` 仍是丢弃输出的隔离边界，尚无 WASAPI/JNA backend。

## 本轮 fresh 验证

以下命令在 Windows PowerShell 中实际执行，均包含 `--rerun-tasks` 并退出 0：

```powershell
.\gradlew.bat :protocol:test --tests "*PacketCodecTest" --tests "*PacketDecoderValidationTest" --tests "*HandshakeGoldenVectorTest" --rerun-tasks
.\gradlew.bat :desktop-app:test --tests "*AudioSessionTest" --tests "*SessionManagerTest" --tests "*AudioChannelHandlerTest" --tests "*AudioServerTest" --rerun-tasks
.\gradlew.bat clean build --rerun-tasks
.\gradlew.bat :protocol:test --rerun-tasks
.\gradlew.bat :desktop-app:test --rerun-tasks
git diff --check
```

在后两条 module test 命令产生的 `build/test-results/test/TEST-*.xml` 中逐个读取 suite attribute 后，literal totals 为：

| Module | Suites | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|---:|
| `protocol:test` | 3 | 28 | 0 | 0 | 0 |
| `desktop-app:test` | 16 | 114 | 0 | 0 | 0 |
| **合计** | **19** | **142** | **0** | **0** | **0** |

`clean build --rerun-tasks`、两个 focused suites 和两个 module suites 都报告 `BUILD SUCCESSFUL`。`git diff --check` 无 whitespace error。`git diff --stat develop...HEAD` 与 source/Wire audit 显示变更限定在此次 handshake response 所需的 protocol、Desktop、测试、协议/架构文档及受版本控制的 wrapper/ignore/support 文档；没有新增依赖，也没有对原有 field 顺序的修改。

## 尚未实现与风险

- Protocol v1 仍为 draft，尚未冻结完整互操作与演进策略。
- Android 尚无 handshake timeout。
- `DISCONNECT` 和 heartbeat ACK 尚未实现（heartbeat timeout 也尚未实现）。
- 尚无 WASAPI 输出；当前不能证明真实声卡播放质量或稳定性。
- 尚无真实 Android-to-Windows 端到端延迟测量，不能证明低于 50 ms 目标。

## 下一里程碑建议

握手合同合入后，优先在 `PcmOutput` 边界实现 WASAPI/JNA backend，并以 fake/生命周期/格式/错误测试保护设备交互；随后在真实 Windows 设备和 Android LAN 链路测量 output buffer、underflow、glitch 与端到端 latency。
