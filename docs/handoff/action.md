# AutoGKD L5 交接 · Action · 设备动作与独立验证

> 给接手的 GPT：先读仓库根目录 `AGENTS.md`，核对当前分支、未提交工作、最新 `origin/dev` 和本任务相关的 PR。保留组员正在做的实现。先列出已有能力和缺口，再在自己的功能分支实现、测试并汇报。涉及共享协议的变更先给出最小差异和样例，等待相关负责人确认，同时继续不依赖该决定的工作。提交、推送和开 PR 按本人的授权执行。

## 共同基线与验收目标

基线为 [dev · c4a86a5e](https://github.com/Akivian/AutoGKD/commit/c4a86a5e7747f0e14ea93faa735be23337ac3b48)。[PR #5](https://github.com/Akivian/AutoGKD/pull/5) 验证固定模型点击，[PR #6](https://github.com/Akivian/AutoGKD/pull/6) 验证 DeepSeek 在专用 Fixture 中的五个场景。当前 Debug 会话仅允许指定按钮点击，正式产品入口尚待接入。

建议首个联合演示为「打开系统设置，进入蓝牙页面，告诉我蓝牙当前是否开启」。只读查询，禁止切换蓝牙、配对或更改系统配置。先在测试应用验证，再由 Harness 负责人组织授权设备联调。若模拟器没有蓝牙或页面缺少可信状态，报告无法判断，在 Fixture 验证开关语义，不能将其算作真实设置验收通过。

## 你的交付边界

LiZhuoyan17 负责执行已经授权的原子动作，并准确报告执行层发生的事情。先读 [动作模块说明](../agent-actions.md) 和 [观察协议](../agent-observation.md)。代码位于 `gkd-app/src/androidMain/` 的 Java/Kotlin 包 `li.gkd.app.agent`。从 AgentAction、AgentActionResult、AgentNodeResolver、AndroidAgentActions 追到 AndroidAgentActionBackend 和 AgentActionExecutor。

已有 click、longPress、input、back、swipe、waitFor、openApp。先核对现有实现及拒绝路径，优先补真实集成缺口。不要重复写执行器、模型解析器或自行扩大生产白名单。

## 第一批交付 · 导航与点击

1. **启动应用**。与 Harness 约定目标包、允许的启动来源及预期前台。测试准确包名、已知别名、未知包和不可启动的应用。通过系统设置主页开始演示，禁用直达蓝牙子页面的捷径。已有启动动作若不能覆盖不同 ROM，先报告解析或启动差异。禁止模糊匹配后启动其他应用。
2. **结果语义**。明确 openApp 的成功代表已提交启动请求。独立检查前台包名和页面是否就绪，由 Harness 决定何时观察。不能用一次固定延时或 SUCCESS 代替前台验证。
3. **点击**。复用实际 AndroidObservation 提供的 Resolver，用当前 observationId 和 nodeId 在本次根节点上复核。失效后不能按文字重搜、坐标兜底或重放点击。区别蓝牙详情行与切换开关，若无法确认安全入口则拒绝并反馈给 Harness。
4. **返回**。先在 Fixture 导航栈测试 BACK。返回没有节点编号，需与 Harness 确认从决策到实际派发之间前台变化时如何拦截。目标已离开、服务断开或任务停止后不应向新应用发送返回事件。已提交动作不可承诺撤销。

## 第二批交付 · 滚动与输入

- 模型描述浏览意图，Harness 负责转换方向，Observation 提供容器及可见边界，Action 接收绝对坐标。向下浏览列表通常对应手指向上滑。先对齐术语和坐标系，避免两层各翻转一次。测试零距离、屏外、空区域、滚动到底及同屏多个容器。用滚动偏移或可见条目核对效果。
- INPUT 需要 Observation 确认当前可编辑目标。输入普通中文、清空、不可编辑、禁用、失效和密码节点分别验证。只在测试应用处理合成文本，不能通过剪贴板或日志泄露输入。真实 Resolver 尚不支持时先用已有单项入口验证，明确标注联调缺口。
- 长按与等待保持现有行为，补充取消测试前先看现有覆盖。新增枚举、动作参数或拒绝码先同步 Harness，避免破坏解析、结果映射和 UI。

## 验收与报告

| 场景 | 独立证据 |
| --- | --- |
| 正常启动或返回 | 目标前台与导航栈符合预期 |
| 点击一次、目标失效 | 点击数分别增加 1、保持不变 |
| 服务不可用、前台变化、取消 | 无意外输入，错误或取消语义清楚 |
| 输入及滚动 | Fixture 内容和偏移符合预期，失败不重复派发 |

沿用既有结果码，例如 NODE_NOT_FOUND、NODE_NOT_ACTIONABLE、OUT_OF_BOUNDS、PACKAGE_NOT_FOUND。按真实契约记录返回值，不为匹配预期把所有失败映射到同一码。报告逐项列出动作、允许前提、返回码、设备后态与尚未联调的依赖。

**Java 优先**。动作参数、节点适用条件、包名解析和结果判断优先扩展现有 Java 类。已有保证不重复校验。保留 Kotlin 串行通道、协程取消和 GKD 平台调用。优先用 Java 为已有失败场景补测试。

## 验证方式

在仓库根目录运行受影响的主机测试。需要设备验收时，先构建两个 Debug APK。

```powershell
.\gradlew.bat :gkd-app:testAndroidHostTest --tests "li.gkd.app.agent.*"
.\gradlew.bat :gkd-android:assembleGkdDebug :gkd-a11y-fixture:assembleDebug
pnpm app-tools device-agent-loop-check --serial SERIAL
```

用隔离模拟器序列号替换 SERIAL。沿用仓库安装、签名与自动化隔离机制，事前记录设置，确认自动化和规则匹配已关闭，finally 恢复并核对。固定模型回归应为两次决策、一步点击、计数 0 → 1。新场景需另附独立断言。未获授权不调用付费模型，不把真实设置页面发给外部服务。

单项回归运行 `pnpm app-tools device-agent-action-check --serial SERIAL`。它使用固定 Resolver，不能单独证明真实 Observation 已接通。

## 交付与协作

- 先交付最小可验证改动，再单独提交后续扩展。不要把同一需求在多个模块各实现一份。共享测试应用和设备脚本如需改动，先约定文件负责人。
- PR 写清基线、接口差异、成功与拒绝样例、实际执行的命令及结果、未测项和依赖。附脱敏证据，禁止提交密钥、设备凭据、真实页面文本或构建产物。卡住时给出复现条件与最小失败样例。
- 课程目标是团队 Java 约 3,000–4,000 行，是否计测试待确认。按生产和测试分列新增与删除行数，可用 `git diff --numstat origin/dev...HEAD -- '*.java'`。不靠空行、重复包装、生成代码或改写无关模块凑数。
