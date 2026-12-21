# AutoGKD L5 交接 · Observation · 界面状态与结构化目标

> 给接手的 GPT：先读仓库根目录 `AGENTS.md`，核对当前分支、未提交工作、最新 `origin/dev` 和本任务相关的 PR。保留组员正在做的实现。先列出已有能力和缺口，再在自己的功能分支实现、测试并汇报。涉及共享协议的变更先给出最小差异和样例，等待相关负责人确认，同时继续不依赖该决定的工作。提交、推送和开 PR 按本人的授权执行。

## 共同基线与验收目标

基线为 [dev · c4a86a5e](https://github.com/Akivian/AutoGKD/commit/c4a86a5e7747f0e14ea93faa735be23337ac3b48)。[PR #5](https://github.com/Akivian/AutoGKD/pull/5) 验证固定模型点击，[PR #6](https://github.com/Akivian/AutoGKD/pull/6) 验证 DeepSeek 在专用 Fixture 中的五个场景。当前 Debug 会话仅允许指定按钮点击，正式产品入口尚待接入。

建议首个联合演示为「打开系统设置，进入蓝牙页面，告诉我蓝牙当前是否开启」。只读查询，禁止切换蓝牙、配对或更改系统配置。先在测试应用验证，再由 Harness 负责人组织授权设备联调。若模拟器没有蓝牙或页面缺少可信状态，报告无法判断，在 Fixture 验证开关语义，不能将其算作真实设置验收通过。

## 你的交付边界

HwF01 负责让调用方从同一次观察中获得模型文本、可执行目标和可信状态。先解决状态后缀与目标校验的耦合。Harness 负责替换两处整行匹配、控制动作权限和判断任务进展。Action 负责派发。保留现有退避重读逻辑在 Android 会话层。

读 [Observation 说明](../agent-observation.md)。重点看 `gkd-app/src/androidMain/java/li/gkd/app/agent/observation/` 下的 AndroidNodes、RawTree、UiTreeCompressor、ObservationSession，以及 Kotlin 的 AndroidObservation。核对 HarnessBoundsTest、ObservationActionTest、ObservationSessionTest。先复现下面两行的差异。

```text
[1] click "蓝牙"
[1] click "蓝牙" checked=false
```

当前 FixtureDecisionModel 用 matchEntire，AndroidAgentSession 按整行相等校验。带后缀时两处都会拒绝。不能靠删除状态或放宽为字符串包含来修复。

## 第一批交付 · 结构化目标与状态

1. 先提交一组真实压缩结果和建议的数据结构。将同帧目标与模型文本一起生成，沿用 Result 的 observationId、packageName、nodeIds、原始边界与失败语义。目标只保存不可变数据，不持有 Android 节点，不允许跨帧缓存。
2. 建议给 Result 增加按字符串编号查询目标的能力。下面是供讨论的样例，字段名尚未定稿，不强制使用 JSON。目标标签来自压缩时已完成消歧的标签，禁止从 modelText 反向解析。

```json
{"observationId":"obs-7","targets":{"1":{"label":"蓝牙","checked":false,"selected":null,"actions":["CLICK"]}}}
```

3. 保留普通按钮输出。区分 checked、selected、enabled 和状态未知。不要把 selected 当成开关状态。禁用项可以展示标签和禁用信息，但不能获得可点击编号。父行可点击且子开关有状态时，保留 childChecked 来源。多个子开关冲突时不能随意选一个代表整行。
4. 先应用包名、可见性、密码过滤、消歧和预算，再发布最终编号。首版仅 CLICK 时，结构化目标键集合与 nodeIds 一致。截断丢弃的目标不可解析，隐藏文本也不能从元数据泄露。
5. 将新增的、会影响目标身份或动作合法性的状态纳入重新读取时的核对。新观察替换旧帧、显式失效、服务重连后都不得复用旧目标。根矩形允许负值，由 AndroidAgentSession 裁剪。
6. **合入前与 Harness 确认**字段、状态缺失语义、父子归属和截断行为。先以增量接口保持原消费者能编译。交付包含状态的目标样本，供 Harness 同步改造 Fixture 和会话白名单。

## 第二批交付 · 输入与滚动

与 Action 对齐编辑节点的可写性、滚动容器方向及可见边界。先提供可验证样例。不能给只支持输入的控件虚构 CLICK，不能给所有容器默认双向滚动。能力与编号的扩展需三方确认后再上线。密码输入和跨包子树继续排除。

## 最小验收矩阵

| 输入 | 必须能证明 |
| --- | --- |
| 普通按钮、同名按钮 | 原格式兼容，无法消歧的目标不派发 |
| 开、关、未知、禁用、选中 | 五种语义可区分，未知不会被读成关 |
| 父行与子开关 | 标签关联正确，子状态来源可追溯 |
| 旧帧同号、状态翻转、节点消失 | 旧引用被拒绝，重新观察后才允许使用 |
| 负根坐标、空交集 | 原树边界保留，Harness 裁剪回归不破坏 |
| 字符与节点预算临界点 | 文本、目标集合与解析能力一致 |

**Java 优先**。在现有 Java 数据模型、压缩及身份复核代码中实现上述行为。协程、会话资源释放沿用 Kotlin。用 Java 编写针对真实压缩输入的回归测试。

## 验证方式

在仓库根目录运行受影响的主机测试。需要设备验收时，先构建两个 Debug APK。

```powershell
.\gradlew.bat :gkd-app:testAndroidHostTest --tests "li.gkd.app.agent.*"
.\gradlew.bat :gkd-android:assembleGkdDebug :gkd-a11y-fixture:assembleDebug
pnpm app-tools device-agent-loop-check --serial SERIAL
```

用隔离模拟器序列号替换 SERIAL。沿用仓库安装、签名与自动化隔离机制，事前记录设置，确认自动化和规则匹配已关闭，finally 恢复并核对。固定模型回归应为两次决策、一步点击、计数 0 → 1。新场景需另附独立断言。未获授权不调用付费模型，不把真实设置页面发给外部服务。

## 交付与协作

- 先交付最小可验证改动，再单独提交后续扩展。不要把同一需求在多个模块各实现一份。共享测试应用和设备脚本如需改动，先约定文件负责人。
- PR 写清基线、接口差异、成功与拒绝样例、实际执行的命令及结果、未测项和依赖。附脱敏证据，禁止提交密钥、设备凭据、真实页面文本或构建产物。卡住时给出复现条件与最小失败样例。
- 课程目标是团队 Java 约 3,000–4,000 行，是否计测试待确认。按生产和测试分列新增与删除行数，可用 `git diff --numstat origin/dev...HEAD -- '*.java'`。不靠空行、重复包装、生成代码或改写无关模块凑数。
