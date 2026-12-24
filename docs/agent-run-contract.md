# Agent 页面接入契约（开发中）

公共类型见 [AgentRun.kt](../gkd-app/src/commonMain/kotlin/li/gkd/app/agent/AgentRun.kt) 与 [AgentSettings.kt](../gkd-app/src/commonMain/kotlin/li/gkd/app/agent/AgentSettings.kt)。本次交付共享契约，Android 宿主和平台获取函数随运行实现另交。UI 先按 `PlatformResult<AgentHost>` 注入，缺少宿主时保持 Unsupported。将同一 host.runs 注入页面，页面不得创建控制器或持有 Android 会话。

## 提交与停止

宿主先调用 `host.load()`。null 表示尚未配置，读取异常单独展示。由用户明确触发 `host.save(settings, apiKey)`，保存时需要完整密钥。save 会覆盖已保存的配置，不得依赖旧密钥仍可读取。Android Keystore 保护本地配置，读取时不向页面返回密钥。只有用户主动选择测试连接时才调用 `host.testConnection()`，这会发出一次可能计费的请求。密钥不进入任务、快照或事件。

页面 ViewModel 持有输入草稿。提交 AgentRequest 时提供 goal、allowedPackages 和 capability，默认 30 步、300 秒。仅允许缩小已保存的应用与能力范围。不要添加手动起始应用选择。AutoGKD 自身不作为任务目标。启动时若前台为宿主且允许 OPEN_APP，单候选直接启动，多候选由模型从允许列表选择，宿主页面不上传。观察模式要求当前前台已获授权。Android 宿主在前台为 AutoGKD 时按上述规则先打开目标应用，宿主页面不上传。观察模式仍要求当前前台已获授权，因此 UI 暂不提供 OBSERVE 选项。

能力上限为 OBSERVE（WAIT）、INTERACT（增加 CLICK、SWIPE、BACK、OPEN_APP）和 FULL（再增加 INPUT、LONG_PRESS）。节点动作只派发给当前帧中列出该动作的编号目标。Android 前台服务及通知停止仍属后续实现。

以下是 UI 可直接构造的请求示例，应用范围必须取自已保存授权。Android 前台服务及通知停止属于后续运行实现。

```kotlin
val request = AgentRequest(
    goal = "查找明天的日程",
    allowedPackages = setOf("example.calendar", "example.clock"),
    capability = AgentCapability.INTERACT,
)
```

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
