# 手机端 · 从屏幕到动作，再回到屏幕

[返回导览](README.md) · [会话和决策](run.md)

屏幕上的“保存”往往只是一个文字节点，真正能接收点击的是外层容器。把屏幕抄成一串文字，模型会知道该点什么，却不知道该点哪里。原型给模型一份短文本，同时在手机端保留文本编号与真实控件的对应关系。两个方向都需要理解这层关系。

<a id="observation"></a>

## UI Observation & Compression

### 第一步，先确定这是谁的窗口

Android 无障碍服务能读取控件的语义树。树里既有按钮和文字，也有只负责排版的容器。弹窗、输入法和前后台切换还会改变当前可操作的窗口。因此，读树的第一件事是确认范围。

`capture` 借用 GKD 的 `MatchingRuntime.nodeReader`，在受控读取中给窗口查询 2 秒预算。`readWindow` 先检查锁屏，再通过 `AndroidAutomationSessions.getRoot` 取得根节点，并在窗口列表中找同 ID 的活动窗口。只采集允许包内、同一窗口中对用户可见的节点。

- 锁屏返回 `device_locked`。根或活动窗口读不到可返回 `window_unavailable`。此时缺少可信观察，不能据此判断页面没有按钮。
- 若当前包不在允许列表中，系统桌面和 GKD 自身允许下一步启动应用，返回 `launch_available`。其他应用返回 `out_of_scope`，Runner 会停止。
- 遍历最多访问 1000 个节点，深度从 0 到 40。计数发生在可见性过滤之前，过滤掉一个节点也会跳过其子树。根被过滤时可返回 `empty_tree`。深层或自绘控件可能无法从这份树恢复。

`describe` 将平台节点转成普通 Kotlin 数据 `AgentUiNode`。它提取简短类名、内容描述和文本、资源 ID、选中或聚焦等状态、可执行动作和屏幕矩形。文本与描述去重。禁用控件不列动作。密码节点隐藏标签、跳过子树、排除 `set_text`。普通消息和联系人姓名仍可能出现，不能把这当成全面脱敏。

### 第二步，删掉容器时保留操作语义

假设原始层级为 `Layout → Row → Button → Text("Save")`。如果只留下可点击节点，按钮会没有名称。如果只留下文字，模型可能选中无法点击的孩子。下面两行是原型测试期望的输出。

```text
[1] Button click @0,0,40,40
  Text "Save"
```

`UiTreeCompressor.compress` 按深度优先顺序遍历。节点有动作、有状态、或具有与上层不同的非空标签时才输出。跳过纯布局时不增加缩进。相同标签的兄弟节点仍可能是两个不同目标。标签会折叠空白，最多取 180 个字符并按 JSON 字符串转义。资源 ID 只取末尾 80 个字符。方括号编号及坐标只给可操作节点。

**最容易破坏的约定是编号与目标同时生效。** 压缩器先拼好整行，确认能装进默认 8000 字符预算才写入，并把可操作节点本身加入 `targets`。遇到首个放不下的行就停止。`[1]` 对应 `targets[0]`，不会出现文字里看不到但仍可操作的预留编号。

手机端用 `IdentityHashMap` 按对象身份找回 Android 节点。即使两个 Kotlin 数据对象所有字段相同，它们也可能是两个独立按钮。压缩器若返回 `node.copy()`，值相等仍无法按原对象找回。现有测试以值比较列表，单靠它不能排除这个问题。

### 第三步，理解“没看到”的含义

采集预算限制读多少节点，压缩预算限制发多少字符。任一阶段触及整体上限都可能使观察的 `truncated` 为真。单字段裁短、不可见子树和无障碍语义缺失则未必改变该标志。字符预算也无法精确预测模型计费所用的 token 数。

**可带走的经验。** 保留父子语义、确定性顺序和编号一致性。可单独研究纯 Kotlin 压缩函数。正式方案若改变输出形式，应先用两个完全同名的按钮、标签在子节点的按钮、恰好溢出一行的树验证目标对应关系。是否采用对象身份、文本缩进、同样的预算或截图补充，留待讨论。

**证据与阅读顺序。** [两个 JVM 测试](../../gkd-app/src/commonTest/kotlin/li/gkd/app/development/agent/UiTreeCompressorTest.kt) 给出上面的真实输出和截断反例。再读 [UiTreeCompressor.kt](../../gkd-app/src/commonMain/kotlin/li/gkd/app/development/agent/UiTreeCompressor.kt) 的输入、输出及 `visit`，最后读 [AgentActionExecutor.kt](../../gkd-app/src/androidMain/kotlin/li/gkd/app/development/agent/AgentActionExecutor.kt) 的 `capture → readWindow → describe` 和 [原有窗口读取入口](../../gkd-app/src/androidMain/kotlin/li/gkd/app/matching/AndroidAutomationSessions.kt)。历史模拟器能读出设置页和联系人编辑框，尚不能说明复杂 WebView、自绘界面或超大列表的覆盖率。

<a id="execution"></a>

## Action Grounding & Execution

### 为什么点第 4 项前要重新读一次

Grounding 指把模型说的“第 4 项”落到此刻真实可操作的控件上。想象模型思考期间，列表顶部插入一条新消息。此时第 4 项仍然存在，内容却变了。仅检查数组下标合法会点错。

原型为每份就绪观察生成 `observationId`。它把路由实例的随机值（盐）、无障碍连接 ID、包、窗口、边界、上层遮挡矩形和**压缩前已采样的树**一起计算成摘要。它描述观察内容，界面相同可以产生相同 ID。`sessionId` 则标识谁有权操作。两者用途不同。单步 `observe` 与 `act` 可以分别开会话，因为盐保存在路由实例上。服务重建后不能继续依赖旧 ID。

以下是节点操作的简化流程。手机收到的是数字和观察 ID，实际动作使用**重新采集**得到的节点。

```text
在 GKD 输入协调器内重新采集
若当前观察不可用，返回对应状态
若观察 ID 已变，返回 stale_target 和当前观察
取 targets[node - 1] 并核对它支持请求的动作
刷新 Android 节点，复查活动窗口和该节点自身的语义
最后核对当前会话，再调用 performAction
```

重新读取有代价。焦点或无关文本变化也可能拒绝一次本来可行的点击。相反，采样范围外的变化未必能被发现。刷新和系统真正处理动作之间仍有时间差。`stale_target` 后应依据新观察重新定位，不能把旧编号直接换上新 ID 再试。

### 不同动作需要不同的证据

| 动作 | 实际路径和边界 |
| --- | --- |
| `click`、`long_press`、`scroll_forward`、`scroll_backward`、`set_text` | 检查正整数编号和节点声明的动作。`refresh()` 成功、窗口仍活动，重新描述的节点自身属性一致，才调用 Android `performAction`。文本替换限可编辑非密码节点，最多 4000 字符 |
| `tap`、`swipe` | 用屏幕像素和 GKD `awaitGesture`。起终点须在窗口内，右边和下边不包含在内。手势外接矩形若与上层窗口相交就拒绝。点击 70 毫秒，滑动默认 300 毫秒，可设 1–1000 毫秒 |
| `back`、`home` | 校验当前观察，调用系统全局动作。返回桌面后可能只剩启动应用可用 |
| `launch` | 不依赖旧编号。检查当前是否允许启动，接受白名单内包名或唯一匹配的应用名。重名返回 `ambiguous_app` 和候选包，启动后另查目标窗口 |
| `wait` | 不依赖旧编号，等待 1–3000 毫秒后再观察，也会占用动作预算 |

坐标手势不要求节点提供动作。外接矩形比实际斜线覆盖更大，可能保守拒绝。坐标在窗口内也不能证明点中预想控件。节点点击失败后，原型没有自动改成点击中心。

### 收到 executed 后还缺哪一步

`dispatchAction` 通过 `MatchingRuntime.coordinator.execute` 与 GKD 共享输入协调。`execute` 在派发结束后释放输入通道，再等约 200 毫秒观察界面。这样由动作本身引发的前台切换可以在新窗口上观察。

普通动作在窗口暂不可读或同窗同树时，每约 120 毫秒再读，额外预算约 750 毫秒。即使没有变化仍可能返回 `executed`。启动则每约 150 毫秒检查目标包及 `ready`，额外预算约 2500 毫秒，无法确认会得到 `launch_unconfirmed`。等待动作走单独路径。这些时间是原型取值，不能保证页面加载完成。

**可带走的经验。** 把目标时效、动作是否获接受和业务结果分开。可参考节点能力检查与手势回调。若正式方案改用选择器或视觉定位，需要重新讨论目标身份、坐标后备策略和副作用不明确时能否重试。尤其要测试“点击保存后网络变慢”这个反例，重复点击可能造成重复提交。

**证据与阅读顺序。** 先看 [AgentProtocol.kt](../../gkd-app/src/commonMain/kotlin/li/gkd/app/development/agent/AgentProtocol.kt) 的动作字段，再看 [AgentActionExecutor.execute 和 dispatchAction](../../gkd-app/src/androidMain/kotlin/li/gkd/app/development/agent/AgentActionExecutor.kt)，对照 [MatchingRuntime](../../gkd-app/src/commonMain/kotlin/li/gkd/app/matching/MatchingRuntime.kt) 和 [A11yGestures.awaitGesture](../../gkd-app/src/androidMain/kotlin/li/gkd/app/matching/action/A11yGestures.kt)。历史模拟器验证了过期拒绝、实际点击、滑动、等待、主页、启动和联系人输入。滑动成功不等于两个节点滚动动作已验证，输入成功也不等于数据已保存。
