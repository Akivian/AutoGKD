# Agent 页面接入契约（开发中）

公共类型见 [AgentRun.kt](../gkd-app/src/commonMain/kotlin/li/gkd/app/agent/AgentRun.kt) 与 [AgentSettings.kt](../gkd-app/src/commonMain/kotlin/li/gkd/app/agent/AgentSettings.kt)。宿主通过 `agentHost()` 取得 Android 应用级 AgentHost，Desktop 返回 PlatformResult.Unsupported。将同一 host.runs 注入页面，页面不得创建控制器或持有 Android 会话。

## 提交与停止

宿主先调用 `host.load()`。null 表示尚未配置，读取异常单独展示。由用户明确触发 `host.save(settings, apiKey)`，保存时需要完整密钥。Android Keystore 保护本地配置，读取时不向页面返回密钥。只有用户主动选择测试连接时才调用 `host.testConnection()`，这会发出一次可能计费的请求。密钥不进入任务、快照或事件。

页面 ViewModel 持有输入草稿。提交 AgentRequest 时提供 goal、allowedPackages 和 capability，默认 30 步、300 秒。仅允许缩小已保存的应用与能力范围。不要添加手动起始应用选择。AutoGKD 自身不作为任务目标。启动时若前台为宿主且允许 OPEN_APP，单候选直接启动，多候选由模型从允许列表选择，宿主页面不上传。观察模式要求当前前台已获授权。

当前设备路径有 WAIT、CLICK 和 OPEN_APP。OBSERVE 仅含 WAIT。INTERACT 和 FULL 暂共用已接通能力，待 Action 前台绑定与 Observation 多动作 Resolver 交付后接入其余动作。UI 不应把待接入动作展示为已支持。

Android 用户任务在前台启动并等待 AgentTaskService 通知就绪。通知只显示步数，停止绑定 runId，任务结束释放。权限不足或服务未能启动时不会继续派发。进程终止不重放未完成操作。Debug Fixture 独立运行，不证明通知入口已验收。

- Accepted 仅表示受理。以 state 为准，任务可能已经结束。
- Busy 表示上一次任务仍在运行或清理。Rejected 保留具体原因，原状态不变。MATCH_ENABLED 提示用户手动关闭规则匹配，保留无障碍服务。
- 停止按钮捕获当时展示的 runId 调用 stop。重复停止或旧 ID 无效。已提交的设备动作无法撤销。

## 展示

通过 collectAsStateWithLifecycle 收集 state。离开页面不停止任务，返回后直接显示最新快照。

| 状态 | 页面行为 |
| --- | --- |
| Idle | 允许提交 |
| Running | 展示 PREPARING、OBSERVING、THINKING 或 EXECUTING，允许停止 |
| Stopping | 等待清理，禁止再次提交。已派发动作返回的结果仍更新统计和记录，任务保持停止中 |
| Finished | 展示 end 和可选回答，允许重新提交 |

快速任务可能跳过中间画面。elapsedMillis 在进度更新和结束时采样。Token 为 null 表示未知。events 最多保留最近 100 条，仅展示已脱敏操作及结果码。MODEL_FINISHED 显示“模型报告完成”，独立验证由测试端负责。

## 统计口径

- `modelCalls` 统计已返回的模型请求，包含传输错误和纠错重试。`invalidDecisions` 只统计决策校验失败。
- `steps` 统计已返回执行结果的动作，包含失败动作。`failedActions` 是其中未成功的次数。授权拒绝不计入这两项。取消时未返回的动作仍可能已经提交给设备。
- `modelMillis` 与 `observationMillis` 分别累计已返回的模型请求和观察耗时。总耗时还包含重试等待、执行及清理时间。
- 每项 Token 单独汇总。任一请求未报告某项时，该项累计值为 null。缓存命中量不重复加到输入用量上。
- 事件时间相对于本次 Runner 开始。事件中的操作和结果使用协议名称，页面自行翻译。错误详情、原始模型回复和控件文本不进入事件。

## Preview 示例

```kotlin
val request = AgentRequest("点击测试按钮", "li.gkd.a11y.fixture")
val snapshot = AgentSnapshot("preview", request, AgentProgress(AgentPhase.THINKING))
val examples = listOf(
    AgentRunState.Idle,
    AgentRunState.Running(snapshot),
    AgentRunState.Stopping(snapshot),
    AgentRunState.Finished(snapshot, AgentEnd.TIMEOUT, null),
)
```

验收时检查页面返回后任务仍可见、旧停止按钮不影响新任务、缺失用量不显示为零。预览数据只传给展示组件。
