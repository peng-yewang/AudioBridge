# AudioBridge 项目接管审计计划

## 目标
审计并修复当前 `develop` 分支中阻止项目编译、测试和继续开发的问题，使协议实现、文档和 Gradle 配置一致，并验证桌面端能够启动和监听配置端口；不实现 Android 或 WASAPI，不推送、不合并。

## 阶段

### 阶段 1：恢复上下文与建立基线（完成）
- 核对分支、工作区、项目约束和最近提交。
- 阅读用户指定的文档、Gradle 配置与模块源码。
- 执行四条基线 Gradle 命令并记录完整失败证据。

### 阶段 2：协议与桌面设计审计（完成）
- 对照协议字段、长度语义、编解码对称性和 TCP 帧处理。
- 审计非法输入防御、依赖配置、服务生命周期与资源释放。
- 形成最小修复设计并确认范围。

### 阶段 3：测试驱动修复（完成）
- 先增加/补齐会失败的协议往返、半包、粘包及非法输入测试。
- 实施最小协议、Gradle 和桌面生命周期修复。
- 同步协议与桌面文档。

### 阶段 4：验证与接管状态文档（完成）
- 执行用户指定的四条 Gradle 命令。
- 启动桌面服务并验证配置端口监听及可控关闭。
- 更新 `docs/00-project/01-CurrentStatus.md`。
- 检查改动仅位于 `develop`，汇总文件、测试和剩余风险。

## 关键约束
- 不实现 WASAPI 与 Android 端。
- 不做无关大规模重构。
- 不推送远程，不合并 `main`。
- 生产代码修复遵循先失败测试、后最小实现。

## 错误记录
| 错误 | 尝试 | 处理 |
|---|---:|---|
| 内置 `rg.exe` 启动被拒绝访问 | 1 | 改用 PowerShell `Get-ChildItem` / `Select-String` 做只读检索 |
| Git 无法读取用户级 ignore 文件 | 1 | 属于沙箱外用户配置；仓库状态仍可读取，后续忽略该警告 |
| Gradle 默认用户目录落到不可写的 `C:\\.gradle` | 1 | 将 `GRADLE_USER_HOME` 定向到仓库内已忽略的 `.gradle`，复用本机 wrapper 分发 |
| `C:\\tmp` 在实际进程中拒绝创建 Gradle 临时目录 | 1 | 不再使用该路径，改用仓库 `.gradle` |
| 基线 build/test 找不到 Java 21 toolchain | 1 | 定位到本机 Corretto 21，后续显式设置 `JAVA_HOME` 后重跑；不降低项目 Java 版本 |
| Decoder 拒绝帧后 EmbeddedChannel 清理再次触发同一异常 | 1 | 测试清理时先移除 decoder、释放其转交的累积 ByteBuf；不改变生产行为 |
| Netty bind 的 `sync()` 原样抛出受检 `BindException`，绕过 `catch(RuntimeException)` | 1 | 资源回滚边界捕获 `Throwable`；清理后原样重抛 `Error`，其余统一为 `IllegalStateException` |

## 下一步
接管审计已完成；下一次开发从 CurrentStatus 的第一条建议开始。
