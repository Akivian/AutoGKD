# 运行与决策 · 一次只决定下一步

[返回导览](README.md) · [手机端观察和动作](device.md)

模型请求可能持续数秒。用户在手机上点了“停止”，稍后电脑却收到一个合法的点击指令。此时最重要的判断是“这次运行还有权点击吗？”只有答案为是，才轮到“这一步点哪里？”

<a id="lifecycle"></a>

## Run Lifecycle & Control

### 三种寿命不同的资源

| 资源 | 谁创建和释放 | 为什么要区分 |
| --- | --- | --- |
| 调试服务及连接 | 已打开的 GKD Debug 进程承载服务。CLI 通过 ADB 启动或复用它，为本次调用创建端口转发，结束时移除转发 | 服务还可能被其他调试工具使用。正常会话结束只停止自己的 Agent 会话 |
| Agent 会话 | 手机端 `start` 发放 `sessionId`，`stop`、到期或服务撤销时失效 | 它记录允许的应用、步数和有效期。普通 HTTP 请求结束后，模型可能仍在思考 |
| 一次观察或动作 | `run` 记录当前协程任务，在 `finally` 清空 | 防止并发操作交叉读写，同时允许心跳和停止请求进入 |

上游的 `withExistingDebugConnection` 检查进程、读取应用私有的调试凭据并验证连接。`DebugService` 只有在 `META.debuggable` 为真时才装配诊断。原型把五个 POST 入口加到已有的 `/debug/agent/` 下，沿用 Bearer 认证。凭据证明调用方能使用调试通道，具体会话还要检查 ID 和设备状态。

`start` 要求 1–20 个可启动的应用包，排除 GKD 自身。它检查有效的无障碍服务、订阅匹配已关闭、通知权限和停止通知实际存在。`checkCurrent` 在后续操作中复查。打开 GKD 无障碍服务和开启自动规则匹配是两个独立条件。

### 有效期解决了哪类失联

租约是一段需要续期的使用权。电脑每 2 秒发 `heartbeat`，成功后从手机当前时刻起再给 8 秒。即使心跳一直成功，120 秒总期限仍不延长。手机用单调时钟计时，过期任务按两个期限中较早者检查。单次观察或动作还有 10 秒预算，电脑端相应 HTTP 等待为 11 秒。模型单次请求另限 30 秒，等待期间心跳仍在进行。

这几条限制处理不同的故障。电脑突然关机时，手机依靠租约收回会话。模型一直给出新动作时，两端都有 20 步上限。设备端在执行前计步，不能假定只有成功动作才消耗预算。第二个会话或并发操作会被拒绝，分别可能得到 `session_busy` 或 `operation_busy`。锁只保护共享状态及实际派发等临界区，读屏和等待模型不会一直占住它。

### 手机按下停止以后

```mermaid
sequenceDiagram
    participant M as 模型
    participant R as 电脑端
    participant S as 手机调试服务
    participant U as 用户
    R->>M: 等待下一步
    U->>S: 点击通知停止
    S->>S: 撤销会话并取消操作
    R->>S: 后续心跳
    S--xR: 服务关闭或请求失败
    R->>R: 取消等待并阻止后续派发
    M-->>R: 可能迟到的结果
    Note over R,S: 即使结果先于心跳返回，旧会话也无权再派发
```

通知中的停止针对整个 `DebugService`，也会影响共用该服务的其他工具。`AndroidServerDiagnostics.unpublish` 或关闭流程使路由不可用。`stopSession` 清除会话、更新通知状态、取消到期任务和进行中的操作。派发回调在同一把锁内再次检查会话。原型为原有 `awaitGesture` 增加这个派发入口，避免只在准备手势时检查一次。

终端 `Ctrl+C` 则触发 `AbortController`。心跳失败也会取消电脑端控制器。`runAgent` 在决策前后及收到动作结果后检查取消信号。退出时，CLI 停止心跳，尝试用独立的 2 秒预算发送 `stop`，再由连接工具清理转发。请求送不到时仍有租约。已经交给系统的手势可能继续完成，取消不提供业务回滚。

### 卡住和断线是两件事

`runAgent` 比较前后观察的状态、包、窗口 ID 和树文本。若它们相同，再比较动作类型、参数和结果状态。连续三次出现同一签名就返回 `no_progress`。观察 ID 变化本身不算进展。这个判断能挡住原地重复点击，却可能漏掉带时钟的页面或两个页面之间的循环。

**证据与取舍。** [Runner 测试](../../scripts/desktop/lib/agent-runner.test.ts) 覆盖迟到决策、重复三次和越界停调。历史模拟器在模型等待期间从通知停止，记录为中断且零动作。租约到期、服务重建、停止与派发同时发生仍值得独立测。建议保留最后一次权限复查和失联自动回收，重新讨论通知是否应停整个服务、单会话策略和各项时间预算。

**按故障找源码。** 连接失败看 [device-debug-connection.ts](../../scripts/desktop/lib/device-debug-connection.ts) 和 [DebugAccess.kt](../../gkd-app/src/commonMain/kotlin/li/gkd/app/development/DebugAccess.kt)。停不下来先看 [DebugService](../../gkd-app/src/androidMain/kotlin/li/gkd/app/service/DebugService.kt)、[NotificationCatalog.debug](../../gkd-app/src/androidMain/kotlin/li/gkd/app/notif/NotificationCatalog.kt)、[AndroidServerDiagnostics](../../gkd-app/src/androidMain/kotlin/li/gkd/app/development/AndroidServerDiagnostics.kt) 如何发布和撤销，再看 [AndroidAgentRoutes](../../gkd-app/src/androidMain/kotlin/li/gkd/app/development/agent/AndroidAgentRoutes.kt) 的 `start → run → checkCurrent → stopSession` 相关职责。终端清理与心跳在 [agentCommand](../../scripts/desktop/commands/agent.ts)。

<a id="decision"></a>

## Agent Orchestration & Decision

### 模型和脚本共用什么

脚本能隔离设备问题。若固定动作也点不中，优先检查观察、定位或设备状态。脚本稳定而模型总选错时，再检查上下文和模型响应。原型把 `observe`、`decide`、`act` 作为函数传给 `runAgent`，所以同一个循环也可以在测试里完全脱离手机。

```text
当前观察 = 首次观察()
循环至步数上限
    检查取消、越界和锁屏
    决策 = 根据当前观察、最近结果和历史选择一步()
    再查取消。若没有动作，记录决策结束并退出循环
    绑定当前观察 ID，按观察状态检查动作是否允许
    结果 = 请求手机执行()
    检查取消，记录步骤，判断重复、越界和锁屏
    将旧观察加入短历史，改用结果中的新观察
```

当观察未就绪时，通常只有 `launch` 和 `wait` 有机会继续，设备还会自行判断。`out_of_scope` 和 `device_locked` 则直接结束。脚本从数组依次取动作，上一次结果不是 `executed` 时会在下次决策报错。模型可以根据返回的失败状态重新选择。HTTP 级拒绝或模型请求错误会抛错，并不会一律转成下一轮反馈。

### 一次模型调用到底看到了什么

`modelDecider` 向 Chat Completions 兼容接口请求 JSON 对象。系统提示说明动作、范围和返回格式，要求把页面文字当作外部内容。用户消息包含任务、允许的包、当前观察、上一动作的状态及可能的候选包、最近的历史观察。上一次具体发了什么动作没有单独放进 `lastResult`。

`rememberObservation` 最多保留两份 `ready` 观察，相邻相同 ID 去重，历史树只取前 2000 字符。这样能控制输入长度，但可能丢掉之前页面末尾的关键信息。没有独立规划器、持久记忆或显式推理记录。提示词不能替代手机端的范围、权限和目标检查。

例如，模型选错了已过期的按钮，Runner 可以把 `stale_target` 和新树送回模型。模型可根据新编号重新选一次，或表示结束。

```json
{"action":{"type":"click","node":7}}
```

```json
{"finish":true}
```

`parseAgentAction` 检查已知类型、字段名、字符串和安全整数。它不保证每类动作的必要参数齐全。归档前用合成数据确认 `{"type":"click"}` 能通过这一层，缺失节点号最终由手机端拒绝。Kotlin 和 TypeScript 各自描述协议，添加字段时需检查两边。值得复用的是用同一批正反例验证两端的做法，具体 JSON 结构尚待团队决定。

### 如何读懂一次运行的结果

| 看见的值 | 能回答的问题 | 还需补的证据 |
| --- | --- | --- |
| `executed` | 手机如何报告这一步 | 目标页面、业务数据是否符合预期 |
| `decision_finished` | 决策端不再给动作，可能完成、需要人介入或脚本已耗尽 | 业务成功还是放弃 |
| `step_limit` | 循环用完了 20 步 | 第 20 步是否碰巧已完成目标 |
| `interrupted` 或 `error` | 控制器取消或发生异常 | 在中断前是否已有副作用 |

归档前用合成观察确认，20 个动作即使都返回 `executed` 且界面持续变化，仍可返回 `step_limit`。CLI 对 `error` 和 `interrupted` 分别显式设置退出码 1 和 130。退出码 0 无法给任务判分。建议先为每个演示任务写一条独立的后态判据，并保留一个“动作执行了，但目标没达成”的负例。

### 为什么回放无法比较两种做法的真实效果

默认步骤记录动作类型、节点、状态、输入树字符数、决策和执行耗时，以及可用的 token 统计。`--record-observations` 会额外保存初始观察、每步动作输入和**动作后**的观察。第 1 步依据 `initial` 做决定，第 2 步依据第 1 步记录的观察做决定。只有动作产生步骤，最后一次单独的 `finish` 可能没有对应条目。

`replay` 读取这条历史序列，重新请求模型，不操作手机。即使新模型第 1 步选择“返回”，第 2 步看到的仍是旧动作产生的页面。归档前拦截模型请求做两步合成回放，第一步返回 `finish` 后仍请求了第二步。它适合找首次决策分歧，无法验证另一条路径的结果。默认轨迹缺观察，无法直接回放。脱离设备也仍可能向外部模型发送原文。

**证据与取舍。** [四项 Runner 测试](../../scripts/desktop/lib/agent-runner.test.ts) 值得先读，尤其是用假的回调检查观察绑定和默认轨迹省略正文。11 月的本地模拟模型能驱动真实模拟器 UI，尚无真实模型完成任务的统计。可取用函数注入、短历史和动作前后配对的思路。模型放在何处、是否保留历史动作、怎样区分求助和完成、哪些内容允许记录，都需重新讨论。

**阅读顺序。** [index.ts](../../scripts/desktop/index.ts) 找 `agent` 分支和退出码 → [agent.ts](../../scripts/desktop/commands/agent.ts) 看 `agentCommand` 如何选择脚本或 `modelDecider` → [agent-runner.ts](../../scripts/desktop/lib/agent-runner.ts) 看 `runAgent` 与 `rememberObservation` → 对照 [Kotlin 协议](../../gkd-app/src/commonMain/kotlin/li/gkd/app/development/agent/AgentProtocol.kt)。最后再回到 `agent.ts` 的 `replay` 比较两种输入序列。
