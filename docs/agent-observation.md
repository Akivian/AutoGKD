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
| left、top、right、bottom | 根节点屏幕像素边界。接入方仍需确定可滑动区域，不能直接保证避开系统栏、输入法和固定控件 |

仅在 failure 为空时消费结果。零目标可以是合法页面。

### 可选中状态

可见、非密码且可选中的节点在标签引号外输出 `checked=true` 或 `checked=false`。例如关闭时输出 `[1] click "蓝牙" checked=false`，开启后输出 `[1] click "蓝牙" checked=true`。非独立子节点的状态随所属行按先序追加 `childChecked=...`，不推断父行本身可选中。不可选中时省略状态。无标签的独立开关只显示为 `text "" checked=false` 等状态行。状态不用于区分同名目标，也不能单独产生编号。预算包含状态，整行放不下时连同编号一起裁掉。

### 跨包与外发边界

只有从根到节点整条路径的包名均与活动根包名一致，节点才可进入模型输出。遇到异包或缺失包名时，整棵子树不贡献普通文字、描述、状态、父行标签、消歧限定词或编号，即使后代重新声明根包名也不恢复输出。此过滤不算预算截断。被排除的节点仍随当前帧保留在本地内存中用于严格复核，其变化仍会使本轮点击失效。密码节点在读取时跳过文字和描述。

包名匹配不能证明内容获准外发，也无法识别宿主以自身包名呈现的第三方内容。Harness 必须在模型请求前核对本轮任务授权及前台应用范围，未明确获准时不发送。仅按需传入 modelText，不上传原树、映射或诊断记录。本模块不发起网络请求。

## 审查重点

1. [RawTree](../gkd-app/src/androidMain/java/li/gkd/app/agent/observation/RawTree.java) 用显式栈按原始孩子顺序遍历。父索引和原始下标共同记录路径。缺失孩子、超出节点上限或混入其他窗口时不发布残树。历史帧不保存 Android 活节点。
2. [UiTreeCompressor](../gkd-app/src/androidMain/java/li/gkd/app/agent/observation/UiTreeCompressor.java) 将文字归给最近的点击目标，独立控件截断归属。优先非空文字，其次描述。不同包的按钮不编号。先按原标签判断重名，再尝试直接父容器限定词，最终仍冲突则降为普通文本。按编号和转义后的 UTF-16 长度取完整行前缀，编号与映射一同裁剪。示例预算 57 时保留网络，56 时只保留标题。
3. [ObservationSession](../gkd-app/src/androidMain/java/li/gkd/app/agent/observation/ObservationSession.java) 核对帧、连接和编号。只遍历 Action 提供的当前根，比较结构及全部采集字段，包括预算外节点。全部一致才返回当前树的父行。Action 随后刷新副本并校验能力。

| 情况 | 调度处理 |
| --- | --- |
| NO_SERVICE、NO_ROOT | 检查服务或活动窗口，暂不发模型请求 |
| INCOMPLETE_TREE、PAGE_CHANGED | 放弃本轮，检查采集上限或重新观察 |
| INVALID_LIMITS | 修正负预算、非正节点上限或放不下头部的字符预算 |
| resolver 返回 null | Action 报 NODE_NOT_FOUND，丢弃旧编号 |
| 读取超时或容量不足 | 观察时异常向上传播，执行时 Action 可报告 NODE_READ_UNAVAILABLE。保留真正的取消信号 |

严格比较可能因倒计时变化而误拒。两次采集之间变走又变回、属性完全相同的不同业务对象以及复核后的变化仍可能漏检。Resolver 参数不含动作类型，调度必须限制节点动作至 CLICK。

## 验收记录

基于 dev `3ec71fd3`。Agent 主机测试 51 项全部通过，其中 Observation 独立测试 15 项、跨模块测试 20 项、已有 Action 测试 16 项。状态与跨包修订在 API 26 和 33 上覆盖状态翻转、编号与预算、子状态、密码、跨包及未知包名子树过滤和本地复核。以下模拟器记录来自该修订前的 CLICK 基线。

Pixel 8 API 34 模拟器复验中，两次独立观察均得到 3 个目标，选中编号 1。Action 分别报告 SUCCESS（53 ms、54 ms），测试应用点击计数依次为 0、1、2。时间只覆盖 Action 执行。此前尝试出现调试连接超时、进程未就绪及一次 NODE_NOT_FOUND。该次拒绝缺少后态和差异字段，原因未定位。成功轮次等待 Activity 启动完成并留出页面加载时间，不能据此推断稳定性或指定生产等待时长。

## 复验

```powershell
.\gradlew.bat :gkd-app:testAndroidHostTest --tests "li.gkd.app.agent.*"
.\gradlew.bat :gkd-android:assembleGkdDebug :gkd-a11y-fixture:assembleDebug
```

- [ObservationSessionTest](../gkd-app/src/androidHostTest/java/li/gkd/app/agent/observation/ObservationSessionTest.java) 覆盖预算、消歧、深树、失效、密码及读取故障。 [ObservationActionTest](../gkd-app/src/androidHostTest/java/li/gkd/app/agent/observation/ObservationActionTest.java) 在 Robolectric API 26 和 33 上使用真实 Action 解析入口，验证刷新次数与拒绝路径。
- 模拟器沿用 Action 的安装、暂停自动化、调试认证和恢复流程。打开测试应用的 agent-actions 场景，确认 agentClicks 为 0。使用同一认证连接连续两次 POST `/debug/android/observation-smoke`，每次等待测试应用的 `files/state.json` 显示计数增加 1。结束时恢复并核对原设置。
- [调试入口](../gkd-app/src/androidMain/kotlin/li/gkd/app/development/ObservationSmoke.kt) 每次独立观察，只在测试包中选择唯一的 Click target。响应含编号、目标数、动作结果和执行耗时，不含页面文本。验收依据是计数 0 → 1 → 2。该检查不调用模型，也不覆盖完整 Harness 决策循环。
