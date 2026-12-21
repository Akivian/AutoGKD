# Android Harness 开发与联调

Harness 在手机进程内执行「观察 → 请求模型 → 校验决策 → 提交一个动作 → 重新观察」。当前设备入口仅用于 Debug 下的 Fixture 验收。脚本模型在手机本地读取 Prompt，测试不发送云端请求。正式页面和真实模型设备联调仍待接入。

## L3 固定模型设备验收

[FixtureAgent](../gkd-app/src/androidMain/kotlin/li/gkd/app/development/FixtureAgent.kt) 只允许在 `li.gkd.a11y.fixture` 中点击一次 `Click target`，任务限时 15 秒。模型首次从当前树中选出唯一目标，执行后动作预算归零，仍可根据新观察报告完成或失败。后文的七种动作属于通用协议，L3 只开放 `CLICK`。

在已配置 SDK 的环境中启动专用模拟器，用 `adb devices` 查找序列号并替换下面的 `SERIAL`。

```powershell
.\gradlew.bat :gkd-android:assembleGkdDebug :gkd-a11y-fixture:assembleDebug
pnpm app-tools device-agent-loop-check --serial SERIAL
```

脚本复用设备安装、暂停自动化、Debug 鉴权和设置恢复流程。打开 Fixture 后通过 `POST /debug/android/agent/start` 受理固定目标，按返回的 runId 查询 `GET /debug/android/agent/{id}`，通过 `POST /debug/android/agent/{id}/stop` 请求停止。服务关闭时取消其所启动的任务。接口不接收任意任务、密钥或包名。

脚本模型仅在初始状态出现唯一目标时提交一次点击，后续观察必须包含 `Clicked 1`。设备脚本独立核对执行步数、模型调用次数、前台及 Fixture 计数，证据位于 `.local/tests/agent-loop/`。型号与速度差异可能影响重新观察时机。此测试不能证明真实模型表现。

点击成功后立即观察。API 37 上曾出现 Fixture 已更新计数而无障碍树仍为上一帧的情况。只有压缩文本完全相同时，设备会话才依次等待 50、100、200、400 ms 后重读，变化或失败即停。每次替换前作废旧帧，不重放点击，不增加动作步数。最终仍无变化时将最后一次观察交给决策循环。

## L4 真实模型设备验收（付费，需显式运行）

使用上面的 Debug 构建和专用模拟器，在本机进程环境中提供 `DEEPSEEK_API_KEY`。只在确认允许将测试目标、Fixture 界面文本和本轮历史发送给 DeepSeek 后运行。不要在测试应用输入私人数据。固定模型的 `device-agent-loop-check` 无需密钥。

```powershell
pnpm app-tools device-agent-flash-check --serial SERIAL --operation ORDER --output .local/tests/agent-flash/order
```

一次命令仅启动指定场景，省略 `--operation` 默认 SINGLE。每次用不同的输出目录保留 `results.json` 和前后截图。测试应用把实际加载的场景写入 `state.json` 的 `probe` 字段。脚本在密钥交接前和任务结束后分别检查场景，再核对点击次数与顺序。

| 场景 | 预期结束 | 设备证据 |
| --- | --- | --- |
| SINGLE | MODEL_FINISHED | Click target 被点击一次 |
| CHOICE | MODEL_FINISHED | 在 Red、Blue 中只点击 Blue |
| ORDER | MODEL_FINISHED | 依次点击 Blue、Red，记录恰好为 Blue Red |
| DONE | MODEL_FINISHED | 初始记录已经是 Blue，零点击 |
| MISSING | MODEL_FAILED | 页面只有 Red 和 Blue，零点击 |

MISSING 只验证模型主动返回失败且没有误点。脚本没有核对失败原因，无法据此证明模型正确识别了 Green 不存在。

Android 端通过 HTTPS 请求 `api.deepseek.com/chat/completions`，使用 `deepseek-flash`，禁用思考并开启 JSON 输出。任务只允许当前 Fixture 场景的按钮点击，最多两步。单次请求 60 秒，任务 140 秒，最多发送 10 次，每次上下文正文限制 9000 字节、输出限制 1024 tokens。测试脚本的费用估算按[官方价格](https://api-docs.deepseek.com/zh-cn/quick_start/pricing)的峰值单价记录，单位为元，用量不全时为 null。实际扣费以服务商账单为准。

密钥通过 ADB 标准输入交给 Debug 应用私有缓存，文件名为 `cache/agent-flash-场景名`。HTTP 只选择预定义场景。应用仅接受 15 秒内的交接文件，读取后删除，脚本在 finally 再清理。主机断电等强制中断可能留下过期文件，复用模拟器前检查并清理。该机制只适用于隔离测试，不用于正式用户的密钥存储。

## Observation 对接入口

[AndroidAgentSession](../gkd-app/src/androidMain/kotlin/li/gkd/app/agent/harness/AndroidAgentSession.kt) 将原始根矩形与宿主屏幕范围取交集。例如根节点的 left 为 -1 时，Harness 使用 0，Observation 仍保留 -1 用于整树复核。空交集返回 INVALID_BOUNDS 并作废该帧。点击始终使用帧 ID 和节点 ID 解析，屏幕交集不代表已验证的滑动安全区域。

下例使用测试应用的按钮，编号格式仅作示例。Observation 可以保留自己的内部模型，接入时一次性转换为 [HarnessObservation](../gkd-app/src/androidMain/java/li/gkd/app/agent/harness/HarnessObservation.java)。

```java
HarnessObservation screen = new HarnessObservation(
    "obs-7", "li.gkd.a11y.fixture",
    "[n1] Click target\nAgent fixture ready",
    java.util.Collections.singleton("n1"),
    0, 80, 1080, 2200
);
```

| 交付信息 | 双方需要保证的行为 |
| --- | --- |
| `id`、`packageName` | 标识本次观察和前台应用。Harness 将本次 ID 绑定到节点动作，越界页面不会发送给模型 |
| `tree`、`nodeIds` | 来自同一次读取。保留有助于判断任务完成的普通文本。集合只放模型可引用的字符串编号，不含截断丢弃的节点 |
| `left, top, right, bottom` | 可滑动区域的屏幕绝对像素，左上包含、右下不包含。Harness 把手指方向换算为坐标 |

Observation 与 Action 通过 [AgentNodeResolver](../gkd-app/src/androidMain/java/li/gkd/app/agent/AgentNodeResolver.java) 解析目标。例如新页面复用 `n1` 时，旧的 `obs-7` 不能解析到新控件。可直接对照 [跨模块测试](../gkd-app/src/androidHostTest/java/li/gkd/app/agent/harness/ObservationBindingTest.java)。

下文 Runtime 指 Harness 的任务运行控制职责，见[运行控制契约](agent-run-contract.md)。当前 Android 会话仅供 Fixture 验收。

## 调用关系

```mermaid
sequenceDiagram
    participant R as Runtime 会话
    participant H as AgentRunner
    participant M as 模型服务
    participant A as AgentActionExecutor
    R->>H: run(task, session)
    loop 会话有效
        H->>R: observe()
        R-->>H: 当前界面或读取失败
        H->>H: 检查包名，重建上下文
        H->>M: 系统约束和本轮输入
        M-->>H: 一条 JSON 决策
        H->>H: 解析、校验、绑定观察 ID
        alt 设备动作
            H->>R: dispatch(screen, action)
            R->>R: 复查授权、预算、前台和确认条件
            opt 允许派发
                R->>A: execute(action)
                A-->>R: AgentActionResult
            end
            R-->>H: Executed 或 Denied
        else 完成或失败
            H-->>R: AgentRunResult
        end
    end
```

[Java 核心](../gkd-app/src/androidMain/java/li/gkd/app/agent/harness)负责业务规则。[Kotlin 接入](../gkd-app/src/androidMain/kotlin/li/gkd/app/agent/harness)负责协程、Ktor 及流式读取 JSON 字段。按 `li.gkd.app.agent.harness` 包查找以下类型。

| 类型 | 责任 |
| --- | --- |
| `AgentTask` | 不可变目标、包名和动作允许列表、最大步数、会话时限、历史窗口 |
| `HarnessObservation` | 一次观察的只读输入，含编号集合及可滑动区域 |
| `PromptBuilder` / `ExecutionHistory` | 从本次运行记录生成模型上下文，维护工作记忆、失败提示与无进展计数 |
| `DecisionFields` / `DecisionParser` | 拒绝重复字段，校验类型、权限、编号与动作参数，生成 `AgentDecision` |
| `AgentDecision.Act / Finish / Fail` | 将设备动作、模型声明完成、模型主动失败分开处理 |
| `AgentRunner` | 每次调用单独创建历史，按顺序组织观察、模型请求、纠错、执行和结束 |
| `DecisionModel` / `OpenAiCompatibleClient` | 提供可替换的单次决策请求，生产客户端调用 Chat Completions |
| `AgentRunResult` | 返回业务终止原因、回答或错误摘要、完成依据、步骤、逐次模型调用与总耗时 |

## 最小接入

以下代码由持有会话的调用方执行。调用方提供任务、已授权会话与可复用的模型客户端。客户端的所有者在生命周期结束时调用 `close()`。

```kotlin
suspend fun runInSession(
    task: AgentTask,
    session: HarnessSession,
    client: OpenAiCompatibleClient,
): AgentRunResult = withTimeout(task.timeoutMillis) {
    AgentRunner(client).run(task, session)
}
```

示例中的 `withTimeout` 表示 Runtime 实施总时限的位置。若已有总截止时间，直接使用该会话的协程。默认值为 5 分钟、30 个动作、最近 10 步历史。Harness 不创建独立 Job，不吞掉取消异常。Runtime 区分用户取消与整体超时并负责回收会话，取消时不会返回普通业务结果。

## 接口讨论清单

以下是 Harness 当前使用的约定和待确认的建议。团队还没有确定生产适配入口。建议先打开 [HarnessSession](../gkd-app/src/androidMain/kotlin/li/gkd/app/agent/harness/AgentRunner.kt) 和 [HarnessObservation](../gkd-app/src/androidMain/java/li/gkd/app/agent/harness/HarnessObservation.java)，逐项确认。

| 优先级和负责人 | 需要拍板的问题 | 建议与验收条件 |
| --- | --- | --- |
| P0 · Harness | 从 GKD 发起任务，首屏还在 GKD 时谁打开目标应用？ | 当前越界首屏会直接结束，模型没有机会调用 `open_app`。首轮由用户先进入目标应用再观察，后续再议受控启动。不要为启动而把 GKD 或桌面内容发给模型 |
| P0 · Harness + Action | 推理期间切换了前台或点击停止，谁在最后一次实际输入前复核？ | Runtime 管理会话授权、互斥和取消。派发必须携带原观察，特别是 `BACK`、`SWIPE` 本身没有节点标识。确认进入 GKD 输入通道后还能在哪里复核，覆盖排队期间状态变化。停止后不得派发迟到决策 |
| P0 · Harness | 允许哪些数据离开设备？发送、支付、删除需要谁确认？ | 进入模型请求前完成数据授权。派发处需要独立的用户确认机制，不能靠 Prompt 鉴权。未接入时限用测试页面。当前 `Denied` 直接结束，若要等待确认应在受控派发中等待，返回前重查会话和目标 |
| P0 · Observation + Action | 同一个 `n1` 在新页面指向其他控件时怎么办？ | Observation 交付同一读取的 ID、前台包名、树、有效编号集合与可滑动区域。截断节点不进入编号集合。Resolver 绑定观察代次，以执行时的活动根节点重定位，失效或歧义返回空。Action 再刷新副本并验证 |
| P1 · Harness | 失败、忙碌和最后一次动作怎样计步？ | Runtime 持有唯一的 `remainingSteps`。每个 `Executed` 扣一步，含 `BUSY` 和失败结果。`Denied`、纠错和模型重试不扣步。归零后仍可观察并返回完成依据，不再派发 |
| P1 · Observation + Harness | 动作后什么时候可读屏，坐标如何约定？ | 约定 `observe()` 交付可用于下一决策的界面或 `Failed` 原因。明确页面过渡、窗口变化和读取失败如何区分。滑动矩形使用屏幕绝对像素，左上包含、右下不包含 |

### 用一个例子对齐三层协议

假设 `obs-7` 的压缩树有 `[n1] Click target`，有效编号集合包含字符串 `n1`。

1. 模型只写 `{"action":"click","nodeId":"n1"}`。解析器拒绝自填观察 ID 和本轮编号集合之外的值。单看 `n1` 无法分辨同号的两个页面。
2. Harness 调用 `AgentAction.click("obs-7", "n1")`，把原屏幕和动作一起交给 `session.dispatch`。同理，模型给出的手指方向在这里换算成像素坐标。[Action 文档](agent-actions.md)中的大写类型、观察 ID 和像素参数描述了执行层所需信息，不能直接当成 Harness 的模型输入格式。
3. 通过会话检查后，Action 调用 `resolve("obs-7", "n1", activeRoot)`。若此时仅有 `obs-8` 有效，解析为空对应 `NODE_NOT_FOUND`。刷新副本后内容变化对应 `STALE_NODE`。两者均需重新观察和决策，不能把旧动作换绑到 `obs-8`。

### 联合验收场景（L3 设备脚本覆盖正常完成）

复用 [FixtureActivity](../gkd-a11y-fixture/src/main/kotlin/li/gkd/a11y/fixture/FixtureActivity.kt) 的 `agent-actions` 场景。先用固定决策和真实观察、执行链，再换成模型。每项从新场景独立开始。按仓库设备验证约束隔离自动化状态，结束后恢复并核对。

| 场景 | 操作 | 独立证据 |
| --- | --- | --- |
| 正常完成 | 在 `li.gkd.a11y.fixture` 中点一次 Click target，再读屏 | 模型给出 `Clicked 1` 依据，测试应用的 `agentClicks` 恰好为 1 |
| 旧观察 | 生成点击决策前撤销旧编号映射，再交回旧点击 | 旧目标不触发，计数保持 0。重新观察后只有新决策可以派发 |
| 迟到动作 | 等待决策期间触发停止，再返回点击 | 无输入，计数保持 0。Runtime 收到取消，不能发布普通失败 |
| 非节点动作 | 推理期间切到另一前台，再返回 `back` | 受控入口拦截，当前页面没有被返回。另测派发后、实际输入前切换 |

[已有动作检查脚本](../scripts/desktop/commands/check-agent-actions.ts)展示如何读取测试应用的 `files/state.json`。其中 `device-agent-loop-check` 使用真实节点解析和 Harness 循环。单项 Action 检查使用测试 Resolver，不能代替闭环验收。

## 模型与决策协议

`OpenAiCompatibleClient(baseUrl, apiKey, model, consent, jsonOutput, timeoutMillis)` 在基地址后追加 `/chat/completions`，以 Bearer 方式鉴权。首个计划验证的服务是 DeepSeek。默认开启 `response_format.type=json_object`，可关闭。远端要求 HTTPS，明文 HTTP 限本机测试地址 `127.0.0.1`。不跟随重定向，模型请求默认 60 秒超时。密钥由调用方提供，模块不保存密钥。 `consent` 为调用方持有的只读授权流。任务撤销授权后保持 false，重新授权应创建新的会话。每次发送前检查授权，在途请求监听撤销并取消。

每轮只接受一个扁平 JSON 对象。下面每行是独立示例，实际动作由任务允许列表决定。

```jsonl
{"action":"click","nodeId":"2","reason":"进入设备信息"}
{"action":"long_press","nodeId":"3"}
{"action":"input","nodeId":"4","text":"示例"}
{"action":"open_app","appName":"com.android.settings","memory":"已读取到版本 16"}
{"action":"swipe","direction":"up"}
{"action":"wait","durationMillis":500}
{"action":"back"}
{"action":"finish","answer":"Android 16","evidence":"当前页面显示 Android 版本 16"}
{"action":"fail","reason":"当前页面需要用户确认"}
```

- 节点动作仅接受当前观察中存在的字符串编号。Harness 绑定生成请求时的观察 ID。输入空串表示清空。
- `open_app` 仅接受允许列表里的完整包名。滑动方向按手指运动解释，支持上下左右四个英文方向值，在可用区域约 20% 至 80% 之间滑动 400 ms。等待时长为 0 至 60000 的整数毫秒。
- 设备动作可选 `reason` 和 `memory`。后者覆盖本任务记忆，省略保留，空串清除，最多 1024 个 UTF-16 代码单元。历史和记忆只能作为数据使用。
- 每轮只给模型当前界面、任务、应用范围、剩余预算、最近动作摘要和记忆。旧页面不会随对话累积。工作记忆可能含有用户信息，调用外部模型前需要明确数据发送范围。
- `MODEL_FINISHED` 表示模型返回了非空回答和依据。程序没有独立验证任务后态，评测时不能直接把它当作成功。最后一次动作后即使预算已耗尽，仍可读屏并提交终止决策，再请求派发则返回 `STEP_LIMIT`。

## 故障与统计

- 单次决策最多纠正两次非法输出，纠错复用原观察。网络 I/O、请求超时、HTTP 408、429 或 5xx 每轮合计最多额外重试一次。鉴权拒绝和不完整的模型响应直接结束。错误响应正文不会写入结果。
- 设备动作从不由传输层重放。节点失效、忙碌和一般执行错误进入下一轮观察，提示模型先检查最新页面。服务、权限、屏幕不可用或动作参数失效会结束任务。模型仍可能再次选择同一动作，敏感行为必须由派发入口把关。
- 连续三次相同动作、目标、输入和结果且动作前后的前台包名及树文本未变时，提示改变策略。第四次仍无进展且还有动作预算时返回 `NO_PROGRESS`。若同时耗尽预算，优先允许最后一轮终止决策，继续请求动作返回 `STEP_LIMIT`。动态文字可能干扰比较，目前不检测跨多个页面的循环。
- 远程模型调用方须在每次发送前复核数据授权，包括同一观察的纠错和网络重试。撤销时取消任务及在途请求，已发送的数据无法撤回。此约束由设备集成层落实，独立于设备动作授权。
- `steps` 记录动作、目标摘要、结果码和耗时。`calls` 记录每次模型请求的模型名、同轮尝试序号、耗时、错误及输入、输出和缓存 Token。缺失统计保留为 `null`。不自动落盘，不保存完整请求、界面树和输入正文到步骤记录。最终回答、证据或错误详情可能包含用户数据。
- 后续可在同任务、初态、动作范围和预算下，比较低成本与高能力模型的独立验收成功率及每个成功任务的成本。当前离线测试不能证明低成本模型已接近高能力模型。

## 主机测试

在仓库根目录执行以下命令，不需要设备或模型密钥。

```powershell
.\gradlew.bat :gkd-app:testAndroidHostTest --tests "li.gkd.app.agent.*"
```

[循环和 HTTP 测试](../gkd-app/src/androidHostTest/kotlin/li/gkd/app/agent/harness) 使用预定义界面、真实动作执行器配合测试后端，以及只监听回环地址的临时 HTTP 服务。覆盖空白纠错、上下文窗口、七种动作、执行反馈、预算边界、重复字段、取消、无进展终止、鉴权错误和用量统计。延迟响应测试约需 11 秒，验证模型思考时间可以超过底层原有的 10 秒读取上限。

[编号绑定测试](../gkd-app/src/androidHostTest/java/li/gkd/app/agent/harness/ObservationBindingTest.java) 在 Robolectric API 26 和 33 上把模型 JSON 解析得到的动作交给真实的 `AndroidAgentActions.resolveNode`。编号映射由测试提供，验证旧观察失效、刷新后文本变化和当前目标通过校验。这些主机测试不调用真实模型，也不替代上面的模拟器验收。
