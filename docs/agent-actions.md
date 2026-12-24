# AutoGKD 第一阶段 · Agent 动作执行模块

成员 A 负责本模块。基于 AutoGKD `dev` 分支（基线提交 `0e8c530e`），面向最小可运行的 Mobile Agent。

## 1. 实现内容

| 动作 | 工厂方法 | 实现方式 |
| --- | --- | --- |
| 点击 | `AgentAction.click(observationId, nodeId)` | GKD `ActionPerformer.ClickNode`，调用节点点击 |
| 长按 | `AgentAction.longPress(observationId, nodeId)` | GKD `ActionPerformer.LongClickNode` |
| 输入 | `AgentAction.input(observationId, nodeId, text)` | Java 调用 `AccessibilityNodeInfo.ACTION_SET_TEXT`，空字符串可清空可编辑节点 |
| 返回 | `AgentAction.back()` | GKD `performActionBack()`，沿用特权按键及无障碍返回能力 |
| 滑动 | `AgentAction.swipe(startX, startY, endX, endY, durationMillis)` | GKD `ActionPerformer.Swipe`，使用绝对屏幕像素坐标 |
| 等待 | `AgentAction.waitFor(durationMillis)` | 协程 `delay`，等待中支持任务取消 |
| 启动应用 | `AgentAction.openApp(nameOrPackage)` | Java 解析明确的包名或别名，通过 PackageManager 获取启动 Intent |

`AgentAction` 使用枚举表示动作类型，由工厂方法构造。模型输出的未知动作名称应由核心调度拒绝，避免进入 GKD 对未知规则动作的默认点击逻辑。

原有 GKD 的订阅模型、规则解析、动作匹配与 HTTP 调试接口均无需修改。

## 2. 面向对象设计

Java 是独立业务逻辑的主要实现语言。Android 的协程接口使用 Kotlin 挂起函数，因此 Kotlin 负责串接这些既有 API。

| 类型 | 职责 |
| --- | --- |
| `AgentAction.java` | 不可变动作模型、枚举、工厂方法、参数校验 |
| `AgentActionResult.java` | 统一结果、失败原因、执行耗时 |
| `AgentAppPackages.java` | 包名验证和应用别名映射 |
| `AgentAppDiscovery.java` / `AgentAppCandidate.java` | 从 GKD 应用目录筛选可启动候选，提供与 `OPEN_APP` 共用的启动入口判定 |
| `AgentNodeResolver.java` | 约定观察模块提供的节点编号解析接口 |
| `AndroidAgentActions.java` | Android 节点刷新与校验、文本输入、应用启动和坐标范围校验 |
| `AgentActionExecutor.kt` | 可取消的执行入口、等待和异常转换，支持注入模拟后端 |
| `AndroidAgentActionBackend.kt` | 接入 GKD 协程输入通道、复用现有点击/长按/滑动/返回动作 |

执行过程：

```mermaid
flowchart TD
    M[Agent 核心调度] --> A[AgentAction]
    A --> E[AgentActionExecutor]
    E --> V{参数合法}
    V -- 否 --> R[AgentActionResult]
    V -- 等待 --> W[可取消 delay]
    V -- 设备动作 --> C[MatchCoordinator]
    C --> B[AndroidAgentActionBackend]
    B --> N[AgentNodeResolver]
    B --> G[GKD ActionPerformer / 特权返回]
    B --> J[Java AndroidAgentActions]
    N --> J
    G --> R
    J --> R
    W --> R
    R --> O[重新观察页面]
```

动作执行复用 `MatchCoordinator.execute(service)` 的串行通道。规则引擎占用通道时返回 `BUSY`，由组长的调度模块决定是否重新观察并重试。协程取消继续向上传播，成员 B 可直接取消运行任务。等待不需要占用设备输入通道。

## 3. 联调接口

源文件位于 `gkd-app/src/androidMain/...` 的 `li.gkd.app.agent` 包。

### UI 树压缩模块提供的输入

每次观察需提供唯一的 `observationId`，以及本次观察中短编号（例如 `n1`）到原始目标的映射。节点映射只在同一次观察有效。

以下代码展示观察模块的接入方式，`observation.resolveCurrent` 代表观察模块根据同一根节点重新定位目标的实现。

```kotlin
val resolver = AgentNodeResolver { observationId, nodeId, root ->
    observation.resolveCurrent(observationId, nodeId, root)
}
// 每次决策按本帧构造，frame 为 Harness 已核对在授权范围内的观察结果
val executor = AgentActionExecutor(
    AndroidAgentActionBackend(resolver, packages, expectedForeground = frame.packageName),
)
```

执行链在 GKD 串行通道中读取当前活动窗口根节点，再把同一个 `root` 传给 `AgentNodeResolver.resolve(observationId, nodeId, root)`。Observation 负责检查观察编号、从当前树重新定位目标、核对路径或其他语义标识，目标无法确认时返回 null。Resolver 处于 `reader.query` 上下文，涉及 Binder 的树遍历应按单次读取使用共享 `reader.read`。

动作执行模块负责刷新已定位节点的副本。刷新通过 GKD 的 `reader.read`，使用已有读取超时和并发资源管理，并对活动窗口、包名、节点属性、可见性、可用性、面积和相应动作能力做最后校验。刷新成功仅表示该节点仍可读取；整页语义一致性和目标重定位属于 Observation。读取超时或资源不足返回 `NODE_READ_UNAVAILABLE` 及 GKD 的具体原因。

点击和长按使用节点级动作。节点不可点击时返回 `NODE_NOT_ACTIONABLE`，系统拒绝动作时返回 `ACTION_REJECTED`。观察失效后不重放、不按文案重搜、不降级为坐标点击。

### L5 接入条件

Harness 判断任务允许的应用和动作，Action 只复核本次请求的真实目标与执行前提，不按应用包名或控件类别追加业务限制。可点击的系统设置行、开关和可勾选控件按普通 CLICK 处理。

BACK 和 SWIPE 没有目标节点，前台绑定通过构造参数 `expectedForeground` 传入。Harness 每次决策用本帧 `ObservationSession.Result.packageName` 构造一次 backend，跨应用后下一帧自然换成新包名，不在派发时从当前前台反推。构造仅包装 Resolver，无设备读取。未绑定时 BACK/SWIPE 一律拒绝，参数不授予模型任何新动作权限。节点动作由 Observation 的一次性帧绑定包名与窗口。

| 动作 | 派发前与结果 | 独立复核 |
| --- | --- | --- |
| OPEN_APP | 仅接受精确包名或配置的别名，启动组件必须属于目标包。无法解析或无启动入口返回 `PACKAGE_NOT_FOUND` | `SUCCESS` 仅表示已提交启动请求。等待新的观察同时确认目标包与页面特征，超时则停止 |
| CLICK | 当前映射失效返回 `NODE_NOT_FOUND`，刷新失败或窗口、内容变化返回 `STALE_NODE`，不可点击、隐藏、禁用返回 `NODE_NOT_ACTIONABLE` | Fixture 以独立点击计数为准。可点击不等于导航安全，点击后由 Harness 重新观察后态 |
| BACK / SWIPE | 在串行通道内重读活动根。无根返回 `SCREEN_UNAVAILABLE`，未绑定返回 `ACTION_REJECTED`，包名与本帧不同返回 `FOREGROUND_CHANGED`。服务不可用返回 `SERVICE_UNAVAILABLE`，协程取消继续传播 | 分别检查导航栈和偏移。根读取与系统派发不具备原子性，同包换页仍需 Harness 检查，已派发动作无法撤回 |
| SWIPE | 两端必须在屏幕和活动根区域内，否则返回 `OUT_OF_BOUNDS`。坐标为绝对像素，向下浏览时由 Harness 指定向上的手势 | 根范围不能区分多个容器。由 Observation 确认可见容器，无法确认则不派发。到底时可能成功但偏移不变，不自动重试 |
| INPUT | 刷新后仍须可编辑、可用且非密码框。拒绝返回 `NODE_NOT_ACTIONABLE`，刷新失败返回 `STALE_NODE` | 仅用合成文本核对 Fixture 内容。真实输入目标的映射待联调，不记录输入值 |

### 核心调度调用方式

在 Android 侧的协程中调用：

```kotlin
val action = AgentAction.click(currentObservationId, "n2")
val result = executor.execute(action)
if (result.isSuccess) {
    // 重新观察，由核心调度根据新页面判断任务是否继续或完成
} else {
    // 根据 result.code / result.message 决定重新观察、重试或终止
}
```

Java 动作模型也可直接调用，例如 `AgentAction.input("obs-1", "n3", "蓝牙")`。实际 `execute` 是挂起函数，在 Kotlin 协程调用即可保留 GKD 的执行取消语义。

以下每行是一个建议的模型动作对象，组长将 JSON 解析为对应工厂方法即可。

```jsonl
{"type":"CLICK","observationId":"obs-1","nodeId":"n2"}
{"type":"INPUT","observationId":"obs-2","nodeId":"n3","text":"蓝牙"}
{"type":"BACK"}
{"type":"SWIPE","startX":540,"startY":1600,"endX":540,"endY":700,"durationMillis":350}
{"type":"WAIT","durationMillis":600}
{"type":"OPEN_APP","appName":"com.android.settings"}
```

包名映射默认识别 `settings`、`设置` 与 `com.android.settings`。其他别名可在创建后端时注入，例如 `AgentAppPackages(mapOf("测试应用" to "org.example.test"))`。

### 应用发现

`AgentAppDiscovery.candidates(inventory, context)` 从 GKD 应用目录 `AppInfoRepository` 的快照提供设备可启动的候选，只读，不启动应用。不维护热门应用别名表，模型与 UI 均使用准确包名。

```kotlin
val snapshot = AppInfoRepository.snapshot ?: return // 首次查询未完成，不能当作空列表
val candidates = AgentAppDiscovery.candidates(snapshot.inventory, app)
```

| 情况 | 处理 |
| --- | --- |
| 同名应用 | 全部保留，按显示名再按包名排序，由 UI 多选、Harness 按范围消歧 |
| GKD 标记 hidden（系统覆盖层、无界面系统包） | 排除 |
| 无启动入口，或入口组件不属于该包 | 排除，与 `OPEN_APP` 使用同一判定 `launchIntent` |
| 快照后已卸载 | 查询时重新核对启动入口，排除 |
| 其他用户空间的应用 | 排除，`startActivity` 只能启动当前用户的应用 |
| AutoGKD 自身 | 排除，宿主不作为任务目标 |

候选只表示查询时可启动，执行 `OPEN_APP` 时仍重新核对。`launchIntent` 沿用 `getLaunchIntentForPackage`，没有桌面入口时会回退到 `MAIN + INFO` 入口，因此候选可能包含无桌面图标但可启动的系统包。

设备证据（2026-12-22，API 37 隔离 AVD）：`device-agent-action-check` 在启动 Fixture 前读取 Debug 路由 `debug/android/agent-app-candidates`，得到 24 个候选，含 Fixture（“GKD accessibility fixture”），不含 GKD 自身，包名无重复。与 `cmd package query-activities -c LAUNCHER` 对照，桌面入口中只有 GKD 未提供；候选中 `com.google.android.apps.restore`、`com.google.android.accessibility.switchaccess`、`com.android.traceur` 无桌面入口，均仅声明 `MAIN + INFO`，属上述回退。随后九步动作检查全部通过。脱敏样例（UI 与 Harness 对齐字段使用）：

```json
[
  {"label":"Camera","packageName":"org.example.camera"},
  {"label":"Camera","packageName":"org.example.camera2"},
  {"label":"设置","packageName":"com.android.settings"}
]
```

公开系统页面 Intent 尚未提供，模型不能提交任意 Intent。

滑动时长允许 1–10000 ms，两个端点不同，坐标在实际屏幕内。等待时长允许 0–60000 ms。这些是第一阶段的默认参数，可在联调中根据演示需求调整。

### 执行结果

| 字段 | 类型与含义 |
| --- | --- |
| `isSuccess()` | Boolean，动作已完成或已派发 |
| `code` | 枚举，成功或具体失败分类 |
| `message` | String，调试与失败处理信息 |
| `elapsedMillis` | long，调用耗时（毫秒） |

| code | 语义 |
| --- | --- |
| SUCCESS | 动作完成或获系统接受，随后应重新观察 |
| INVALID_ARGUMENT | 动作参数非法 |
| SERVICE_UNAVAILABLE | 无障碍/自动化会话不可用 |
| BUSY | GKD 输入通道已被占用 |
| NODE_NOT_FOUND | 节点编号或观察编号不在当前映射中 |
| NODE_READ_UNAVAILABLE | GKD 节点读取超时、容量不足或 reader 已关闭 |
| STALE_NODE | 节点刷新失败、窗口变化或节点内容变化 |
| NODE_NOT_ACTIONABLE | 节点隐藏、禁用、无面积或缺少相应点击、长按、输入能力 |
| SCREEN_UNAVAILABLE | 活动窗口根节点不可用 |
| OUT_OF_BOUNDS | 滑动/坐标超出范围 |
| PACKAGE_NOT_FOUND | 未知应用别名、不可见应用或没有启动 Activity |
| PERMISSION_DENIED | Android 拒绝操作 |
| ACTION_REJECTED | GKD 或无障碍动作返回失败，或全局动作未绑定预期前台 |
| EXECUTION_ERROR | 其他可恢复执行异常，派发结果未知，需先核对后态 |
| FOREGROUND_CHANGED | 活动窗口已不属于本帧应用，未派发。不应提示模型换控件重试 |

五类失败按码区分，消费者不依赖 message：目标失效为 `NODE_NOT_FOUND` / `STALE_NODE`，能力不符为 `NODE_NOT_ACTIONABLE`，前台变化为 `FOREGROUND_CHANGED`（节点动作因帧绑定表现为 `NODE_NOT_FOUND`），系统拒绝为 `ACTION_REJECTED` / `PERMISSION_DENIED`，结果未知为 `EXECUTION_ERROR`。

核心调度将输入动作的成功结果转换为 JSON 后，可采用以下格式。

```json
{"success":true,"code":"SUCCESS","message":"Action completed or dispatched","elapsedMillis":18}
```

这表示底层接受了操作。页面是否发生变化、目标设置是否已经打开，交给核心调度模块在下一次观察后验证。

## 4. 测试与演示

测试位于以下两个文件，覆盖统一执行入口与 Android 适配逻辑。

- `gkd-app/src/androidHostTest/kotlin/li/gkd/app/agent/AgentActionExecutorTest.kt`：合法动作分发、非法输入拦截、失败码保留、异常归一化、等待取消、包名解析和滑动边界。模拟后端通过实际 `AgentActionExecutor` 入口执行。
- `gkd-app/src/androidHostTest/java/li/gkd/app/agent/AndroidAgentActionsTest.java`：通过 Robolectric 在 Android API 26 和 33 上调用实际 Java 适配类，验证当前观察编号、节点刷新副本、过期及失效节点、Unicode/空字符串输入、启动 Intent 和不存在应用的返回结果。
- `gkd-app/src/androidHostTest/java/li/gkd/app/agent/AgentAppDiscoveryTest.java`：应用候选的同名保留、排序，以及 hidden、无入口、已卸载和其他用户应用的排除。

本地验证记录（2026-12-20）：

| 验证项目 | 结果 |
| --- | --- |
| Java 源文件 | 5 个生产 Java 文件通过 `javac --release 11`，使用 Android SDK 37 |
| 动作执行契约与模拟后端 | Gradle Android Host Test，6 项测试全部通过 |
| Java Android 适配逻辑 | Robolectric API 26 / 33，10 项测试全部通过；累计 16 项，0 失败、0 错误 |
| Android 协程适配层 | 通过实际仓库的 `:gkd-app:compileAndroidMain` 和 `:gkd-app:compileAndroidMainJavaWithJavac` |
| AIDL | 英文路径下重新生成 Debug、Release 的 8 个 Java 文件，严格 UTF-8 解码全部通过 |
| 完整 Android 项目编译 | `:gkd-android:assembleGkdDebug` 返回 `BUILD SUCCESSFUL` 并产出可安装 APK |
| 设备操作 | Android Emulator API 37（x86_64），7 项真实原子动作和 2 项失败路径全部通过，详见下方记录 |

本机有 Android SDK 时，从项目根目录运行相应 Android Host Test 任务。例如：

```powershell
.\gradlew.bat :gkd-app:testAndroidHostTest --tests "li.gkd.app.agent.*"
```

### Windows 下 AIDL 编译错误处理

Android Build-Tools 37 的 AIDL 在生成 Java 文件时会把完整命令行写入注释。Windows 本地代码页中的非 ASCII 路径可能被写入 UTF-8 源码文件，导致 AIDL 依赖文件解析报 `MalformedInputException` 或 javac 报不可映射字符。这里通过调整本机路径和进程临时目录处理该问题。

以英文路径 `C:\AutoGKD-build` 为例，将仓库、SDK 和 Gradle 缓存放在该目录下，并在仓库根目录执行：

```powershell
$env:ANDROID_HOME = "C:/AutoGKD-build/sdk"
$env:GRADLE_USER_HOME = "C:/AutoGKD-build/gradle-cache"
$env:TEMP = "C:/AutoGKD-build/tmp"
$env:TMP = $env:TEMP
New-Item -ItemType Directory -Force -Path $env:TEMP | Out-Null
$vm = "-Dorg.gradle.jvmargs=-Xmx4g -XX:+HeapDumpOnOutOfMemoryError -Dfile.encoding=UTF-8 -XX:+UseParallelGC -XX:MaxMetaspaceSize=2g -Djava.io.tmpdir=C:/AutoGKD-build/tmp"
.\gradlew.bat :gkd-aidl:compileReleaseAidl :gkd-aidl:compileDebugAidl --rerun-tasks --no-daemon $vm
.\gradlew.bat :gkd-app:testAndroidHostTest --tests "li.gkd.app.agent.*" :gkd-android:assembleGkdDebug --no-daemon $vm
```

SDK 需要 Android API 37 和 Build-Tools 37.0.0。项目本身的 AIDL 协议及生成逻辑无需改动。本次验证使用该方式重新生成并编译了项目。

### Android 设备执行记录

2026-12-20，独立 Android Emulator（API 37、x86_64、1080 × 2400），GKD Debug 与 `li.gkd.a11y.fixture` 均使用项目现有 Debug 签名。测试关闭自动匹配并使用实际无障碍服务，调用链为认证 Debug 测试路由 → `AgentActionExecutor` → `AndroidAgentActionBackend` → GKD `MatchCoordinator` / `ActionPerformer` / Android API。固定 resolver 从执行时传入的根节点读取 fixture 的真实控件，无需 Observation 或 Harness。

| 动作 | 调用示例 | 结果 / 耗时 | 实际验证 |
| --- | --- | --- | --- |
| 启动 | `openApp("li.gkd.a11y.fixture")` | SUCCESS / 43 ms | 测试 Activity 进入前台并生成新状态 |
| 等待 | `waitFor(600)` | SUCCESS / 602 ms | 实际等待达到 600 ms |
| 点击 | `click("agent-smoke", "n-click")` | SUCCESS / 40 ms | 控件点击回调计数 1 |
| 长按 | `longPress("agent-smoke", "n-long")` | SUCCESS / 520 ms | 控件长按回调计数 1 |
| 输入 | `input("agent-smoke", "n-input", "Agent 蓝牙")` | SUCCESS / 58 ms | 实际 EditText 显示中英文内容，TextWatcher 同步确认 |
| 旧观察 | `click("old-observation", "n-click")` | NODE_NOT_FOUND / 5 ms | 点击计数保持 1 |
| 不可点击 | `click("agent-smoke", "n-root")` | NODE_NOT_ACTIONABLE / 8 ms | 点击计数保持 1 |
| 滑动 | `swipe(540, 1920, 540, 960, 450)` | SUCCESS / 524 ms | ScrollView 的 scrollY 从 0 增加至 1257 px |
| 返回 | `back()` | SUCCESS / 13 ms | Activity 退出前台，ADB 核对前台应用变化 |

2026-12-22 在同一 AVD 上以 L5 改动重跑 `device-agent-action-check`，9 步与预期一致：启动 31 ms，等待 601 ms，点击、长按计数各 0 → 1，输入框为“Agent 蓝牙”，旧编号 `NODE_NOT_FOUND`，不可点击根 `NODE_NOT_ACTIONABLE`，滑动偏移 0 → 1225 px，返回离开 Fixture。首轮被 System UI 无响应弹窗占据前台，点击在解析阶段返回 `NODE_NOT_FOUND`，未派发；点击弹窗“等待”后原脚本重跑通过。

设备脚本位于 `scripts/desktop/commands/check-agent-actions.ts`，固定测试接口仅在 Debug 认证诊断服务中装配。脚本验证真实 fixture 状态、返回码、耗时和 ADB 前台 Activity，生成 `results.json` 及六张实际屏幕截图，并在结束时恢复自动化、匹配和无障碍设置。

```powershell
.\gradlew.bat :gkd-android:assembleGkdDebug :gkd-a11y-fixture:assembleDebug
pnpm app-tools device-install --serial emulator-5560
pnpm app-tools device-agent-action-check --serial emulator-5560 --output .local/tests/agent-actions
```

如为新的模拟器，首次打开 GKD 后按需允许通知以启动 Debug 服务。测试 fixture 会保留在本轮测试应用记录中，整轮结束可使用现有 `device-test-apps --operation cleanup` 工具清理。

联调从 `openApp("设置")` 打开主页，不使用蓝牙子页捷径。由 Harness 重新观察并确认前台和页面，不以固定等待代替检查。仅在隔离设备上验收，Fixture 回归不代表真实设置验收。

各设备的设置界面、应用包可见性、系统后台启动限制可能有差异，实际页面节点编号由 UI 树压缩模块提供，必须在设备联调时记录执行结果。

## 5. 答辩素材

**个人贡献。** 基于 GKD 的既有动作执行实现，设计统一的 Agent 原子动作契约，补充文本输入、等待和启动应用。通过 Java 负责数据模型、校验及独立 Android 业务逻辑，借助 Kotlin 调用原项目的协程执行通道。

**设计亮点。** 一套动作对象屏蔽底层差异；节点使用“观察 ID + 节点 ID”定位并刷新校验；失败结果可供核心调度恢复；现有串行输入通道减少规则和 Agent 同时操作导致的冲突。

**答辩演示。** 展示动作请求、对应的底层 UI 操作、返回结果与下一次观察。特别说明成功码的含义，以及任务取消时等待协程退出的行为。

**常见答辩问题**

- 为什么要复用 GKD 的执行器？它已经实现了节点点击、坐标手势、特权返回和串行协调，Agent 只需补充任务所需的动作契约与缺失能力，降低重复开发成本。
- UI 节点编号变化时怎么处理？编号绑定到当次观察，由 UI 树压缩模块维护映射，动作开始时刷新实际节点，失效则反馈给调度重新观察。
- 如何支持用户中断？Agent 在协程中执行动作，等待可取消，设备动作沿用 GKD 的协程取消与输入通道清理机制。运行控制模块负责发起取消。

## 6. 参考资料

- [AutoGKD 第一阶段](https://autogkd.yuque.com/org-wiki-autogkd-vqcg0a/tw6v96/wrve4tyunohyx9bx)
- [AutoGKD Agentic 化调研](https://autogkd.yuque.com/org-wiki-autogkd-vqcg0a/ng8ud4/zlclolgohbtfct0i)
- [AutoGKD 合并与路线建议](https://autogkd.yuque.com/org-wiki-autogkd-vqcg0a/tw6v96/umlgx9rhzvxwbf7f)
- [Android Gradle KMP 插件 Java 源码支持](https://developer.android.com/kotlin/multiplatform/plugin)
- [AutoGKD 基线仓库](https://github.com/Akivian/AutoGKD)
