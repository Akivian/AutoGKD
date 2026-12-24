# Agent Observation · 点击目标的采集与复核

当前支持单任务串行观察和 CLICK。每个任务创建一个 [AndroidObservation](../gkd-app/src/androidMain/kotlin/li/gkd/app/agent/observation/AndroidObservation.kt)，同时交给 [Action](agent-actions.md) 作为 AgentNodeResolver。调度器负责限制动作、关联请求、取消任务和决定下一次观察时机。

## 一次请求

以下 Kotlin 片段演示一个已获准的点击，预算为示例值。实际调度需在派发前检查任务状态、前台范围和动作权限。

```kotlin
val observation = AndroidObservation()
val executor = AgentActionExecutor(AndroidAgentActionBackend(observation))
val frame = observation.observe(maxNodes = 512, maxTargets = 64, maxChars = 8000)
if (frame.failure != null) return
try {
    // chooseClick 代表调度器的一次决策，仅返回本轮选中的字符串编号
    val key = chooseClick(frame.modelText)
    if (key !in frame.nodeIds) return
    val result = executor.execute(AgentAction.click(frame.observationId, key))
    // 根据 result 决定重新观察或结束任务
} finally {
    observation.invalidate(frame.observationId)
}
```

将请求发出时的帧与回复绑定。即使两次页面相同，也不能用最新帧 ID 补齐旧回复。每次开始观察都会丢弃上一帧。匹配帧在复核前即消费，编号错误或页面变化都不能重放。旧 ID 不会清除新帧。取消、接管、非节点动作以及 Action 提前失败时，通过上面的 finally 释放尚未消费的帧。

## 交给 Harness 的数据

合成设置页的可点击行位于根的第 1 号孩子，其第 0 号孩子提供文字“网络”。下标从 0 开始。

```text
app=demo.settings truncated=false
text "设置"
[1] click "网络"
[2] click "蓝牙"
```

| Result 字段 | HarnessObservation 字段与用法 |
| --- | --- |
| observationId | id，调度本地保存，不让模型生成 |
| packageName | packageName，根节点包名，发送前校验应用范围 |
| modelText | tree，按 LF 分行，标签用 JSON 字符串转义 |
| nodeIds | nodeIds，仅包含已显示的目标，如 "1"、"2" |
| targets | 只读 `Map<String, ObservationSession.TargetInfo>`，与 nodeIds 同键。当前 Harness 适配器尚未转交此字段 |
| left、top、right、bottom | 根节点屏幕像素边界。接入方仍需确定可滑动区域，不能直接保证避开系统栏、输入法和固定控件 |

仅在 failure 为空时消费结果。零目标可以是合法页面。

### 控件状态与子分组

可见、非密码节点只有在可勾选时才输出 `checked=true` 或 `checked=false`，缺省不能当作关。`selected=true` 独立表示选中，不能据此判断开关。`enabled=false` 表示禁用，该控件不获得编号。状态不能单独产生编号或区分同名目标。选中标记变化也会使原帧的点击复核失败。

非独立子状态显示在所属控件下方。以下合成例子中的父行可点击，子开关已开启且禁用，不能据此推断点击父行的效果。

```text
[1] click "蓝牙"
  text "" checked=true enabled=false
```

含子状态的行内按原始顺序保留必要的分叉，用 `group` 和缩进表达共同祖先。无信息的分支不输出，单分支布局可收缩。分组只提供结构证据，不按相邻顺序配对标签和开关。独立控件另起行。预算按整行及所属详情计算，放不下时一起裁掉，后续行也不再编号。普通无状态按钮仍使用原格式。

### 同帧目标样例

按 `frame.targets[id]` 读取同一帧的目标。标签使用消歧后的原文，保留原始换行和引号，不含编号、动作前缀或状态后缀。失败时映射为空。不可变快照不延长编号有效期。调用方仍须校验任务权限及动作效果，不能仅凭编号认定点击会进入详情。

以下 JSON 仅展示字段，未引入序列化协议。上面的蓝牙父行对应：

```json
{"1":{"label":"蓝牙","checked":null,"selected":false,"enabled":true,"children":[{"depth":1,"label":"","checked":true,"selected":false,"enabled":false}]}}
```

`children` 为按先序排列的只读 `List<ObservationSession.ChildInfo>`，深度按压缩后结构计算，直接子项为 1。空字符串表示无标签状态项，null 标签表示纯分组，忽略该组的布尔字段。独立禁用项只进入模型文本。例如：

```text
[1] click "同步" checked=false selected=true
text "定位" enabled=false
```

```json
{"1":{"label":"同步","checked":false,"selected":true,"enabled":true,"children":[]}}
```

同名目标先消歧再裁剪。若预算只容纳工作资料的连接入口，个人资料入口不会出现在映射中。

```text
app=demo.settings truncated=true
[1] click "工作 / 连接"
```

```json
{"1":{"label":"工作 / 连接","checked":null,"selected":false,"enabled":true,"children":[]}}
```

### 跨包与外发边界

只有从根到节点整条路径的包名均与活动根包名一致，节点才可进入模型输出。遇到异包或缺失包名时，整棵子树不贡献普通文字、描述、状态、父行标签、消歧限定词或编号，即使后代重新声明根包名也不恢复输出。此过滤不算预算截断。被排除的节点仍随当前帧保留在本地内存中用于严格复核，其变化仍会使本轮点击失效。密码节点在读取时跳过文字和描述。

包名匹配不能证明内容获准外发，也无法识别宿主以自身包名呈现的第三方内容。Harness 必须在模型请求前核对本轮任务授权及前台应用范围，未明确获准时不发送。仅按需传入 modelText，不上传原树、映射或诊断记录。本模块不发起网络请求。

## 审查重点

1. [RawTree](../gkd-app/src/androidMain/java/li/gkd/app/agent/observation/RawTree.java) 用显式栈按原始孩子顺序遍历。父索引和原始下标共同记录路径。缺失孩子、超出节点上限或混入其他窗口时不发布残树。历史帧不保存 Android 活节点。
2. [UiTreeCompressor](../gkd-app/src/androidMain/java/li/gkd/app/agent/observation/UiTreeCompressor.java) 将文字归给最近的点击目标，独立控件截断归属。优先非空文字，其次描述。不同包的按钮不编号。先按原标签判断重名，仅使用普通直接父容器自身的文字或描述作为限定词。独立控件（含禁用控件）不提供限定词，最终仍冲突则降为普通文本。按编号和转义后的 UTF-16 长度取完整行前缀，编号与映射一同裁剪。示例预算 57 时保留网络，56 时只保留标题。
3. [ObservationSession](../gkd-app/src/androidMain/java/li/gkd/app/agent/observation/ObservationSession.java) 核对帧、连接和编号。只遍历 Action 提供的当前根，比较结构及全部采集字段，包括预算外节点。全部一致才返回当前树的父行。Action 随后刷新副本并校验能力。

| 情况 | 调度处理 |
| --- | --- |
| NO_SERVICE、NO_ROOT | 检查服务或活动窗口，暂不发模型请求 |
| INCOMPLETE_TREE、PAGE_CHANGED | 放弃本轮，检查采集上限或重新观察 |
| INVALID_LIMITS | 修正负预算、非正节点上限或放不下头部的字符预算 |
| resolver 返回 null | Action 报 NODE_NOT_FOUND，丢弃旧编号 |
| 读取超时或容量不足 | 观察时异常向上传播，执行时 Action 可报告 NODE_READ_UNAVAILABLE。保留真正的取消信号 |

严格比较可能因倒计时变化而误拒。两次采集之间变走又变回、属性完全相同的不同业务对象以及复核后的变化仍可能漏检。Resolver 参数不含动作类型。编号目标在文本中列出设备报告的动作，例如 `[1] click,input "搜索框"`、`[2] long_press "更多"`；只可点击的目标仍写作 `[3] click "搜索"`。`TargetInfo.actions` 给出同一串动作。调度只派发目标列出的节点动作，Action 在执行前按实时节点复核。可编辑但不可点击、只能长按的节点同样获得编号；密码节点不编号。

## 验收记录

L5 基于 dev `961965e5`。Agent 主机测试 93 项全部通过，其中 ObservationSessionTest 23 项、ObservationActionTest 22 项、HarnessBoundsTest 2 项。覆盖只读快照、同帧编号、禁用控件消歧边界、分组与裁剪，Robolectric 在 API 26 和 33 上覆盖选中态变化及跨包过滤。以下模拟器记录来自早期 CLICK 基线，不覆盖 L5 接口或真实设置页面。

Pixel 8 API 34 模拟器复验中，两次独立观察均得到 3 个目标，选中编号 1。Action 分别报告 SUCCESS（53 ms、54 ms），测试应用点击计数依次为 0、1、2。时间只覆盖 Action 执行。此前尝试出现调试连接超时、进程未就绪及一次 NODE_NOT_FOUND。该次拒绝缺少后态和差异字段，原因未定位。成功轮次等待 Activity 启动完成并留出页面加载时间，不能据此推断稳定性或指定生产等待时长。

## 复验

```powershell
.\gradlew.bat :gkd-app:testAndroidHostTest --tests "li.gkd.app.agent.*"
.\gradlew.bat :gkd-android:assembleGkdDebug :gkd-a11y-fixture:assembleDebug
```

- [ObservationSessionTest](../gkd-app/src/androidHostTest/java/li/gkd/app/agent/observation/ObservationSessionTest.java) 覆盖预算、消歧、深树、失效、密码及读取故障。 [ObservationActionTest](../gkd-app/src/androidHostTest/java/li/gkd/app/agent/observation/ObservationActionTest.java) 在 Robolectric API 26 和 33 上使用真实 Action 解析入口，验证刷新次数与拒绝路径。
- 模拟器沿用 Action 的安装、暂停自动化、调试认证和恢复流程。打开测试应用的 agent-actions 场景，确认 agentClicks 为 0。使用同一认证连接连续两次 POST `/debug/android/observation-smoke`，每次等待测试应用的 `files/state.json` 显示计数增加 1。结束时恢复并核对原设置。
- [调试入口](../gkd-app/src/androidMain/kotlin/li/gkd/app/development/ObservationSmoke.kt) 每次独立观察，只在测试包中选择唯一的 Click target。响应含编号、目标数、动作结果和执行耗时，不含页面文本。验收依据是计数 0 → 1 → 2。该检查不调用模型，也不覆盖完整 Harness 决策循环。
