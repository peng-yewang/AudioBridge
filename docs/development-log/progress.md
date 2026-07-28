# AudioBridge 接管审计进度

## 2026-07-27
- 启动接管审计。
- 读取并采用 planning-with-files、systematic-debugging、test-driven-development、writing-plans、verification-before-completion 的工作约束。
- 确认仓库位于 `develop` 分支，检查最近提交。
- 创建持久化计划、发现和进度文件。
- 记录 `rg.exe` 权限错误及 PowerShell 替代方案。
- 完成 README、根/模块 Gradle、项目愿景和 SRS 的首轮阅读。
- 完成 `docs/02-architecture` 全部七份架构文档阅读，记录包头、PCM、Discovery 和线程模型待核对点。
- 完成 `docs/03-protocol` 与 `docs/04-desktop` 全部文档阅读，发现 Audio/Handshake 字段、最大长度和非法帧策略存在文档内冲突。
- 完成 protocol 与 desktop-app 全部源码/现有测试阅读，定位流边界校验和 Netty 生命周期根因。

## 验证记录
- 基线 `gradlew.bat projects`：成功，识别 root/common/protocol/desktop-app。
- 基线 `clean build`、`:protocol:test`、`:desktop-app:test`：均在任务执行前失败，原因是 Gradle 运行环境未自动发现 Java 21；已定位本机 `C:\\Users\\pengy\\.jdks\\corretto-21.0.10` 与 `21.0.11`，待显式设置后重跑。
- 使用 Java 21 与仓库内离线缓存后，基线 `clean build`、`:protocol:test`、`:desktop-app:test` 均成功；desktop test 为 `NO-SOURCE`。
- 新增协议测试 RED：14 个测试中 7 个按预期失败，覆盖所有已确认的校验缺口。
- 首次 GREEN 运行中，生产 Decoder 已正确抛出异常，但 5 个测试在 `finishAndReleaseAll` 时对未消费坏帧二次解码；调整测试清理顺序以先移除 decoder 并释放 cumulation。
- 协议 14 个测试全部通过。
- 桌面测试 RED 首先以 6 个缺失 API 编译错误证明生命周期接口尚不存在；最小实现后 3 个测试中 2 个通过，绑定失败因 Netty sneaky-throw 的 `BindException` 绕过 RuntimeException catch，已针对根因调整回滚边界。
- Desktop 生命周期 3 个测试全部通过；端口解析再经 RED/GREEN 增加 3 个测试，Desktop 当前共 6 个测试。
- 重写 README 与四份协议文档，使 wire format、长度与实现一致；为四份 Desktop 设计文档标注“目标设计”边界。
- 创建 `docs/00-project/01-CurrentStatus.md`，记录完成项、修复、可运行状态、未实现项、下一阶段、验证命令与风险。
- 真实启动 `:desktop-app:run --args="30123"`，独立 TCP client 成功连接 `127.0.0.1:30123`；终止专用验证进程后确认端口关闭。
- 最终原样执行 `projects`、`clean build`、`:protocol:test`、`:desktop-app:test`，四条均 `BUILD SUCCESSFUL`。
- 额外 `--rerun-tasks` 强制执行全部测试：protocol 14/14、desktop-app 6/6，0 failure、0 error、0 skipped。
- `git branch --show-current` 确认为 `develop`；未提交、未推送、未合并。
- 最终自审把 EventLoop 构造与 stop 清理放入嵌套 `finally`，避免任一清理异常跳过其余资源；随后 `clean build --rerun-tasks` 15 个 task 全部实际执行并成功。
