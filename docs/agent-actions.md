# AutoGKD 第一阶段 · Agent 动作执行模块

成员 A 负责本模块。基于 AutoGKD `dev` 分支（基线提交 `0e8c530e`），面向最小可运行的 Mobile Agent。

## 1. 实现内容

| 动作 | 工厂方法 | 实现方式 |
| --- | --- | --- |
| 点击 | `AgentAction.click(observationId, nodeId)` | GKD `ActionPerformer.Click`，优先节点点击，必要时沿用 GKD 的中心点点击 |
| 长按 | `AgentAction.longPress(observationId, nodeId)` | GKD `ActionPerformer.LongClick` |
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

每次观察需提供唯一的 `observationId`，以及本次观察中短编号（例如 `n1`）到原始 `AccessibilityNodeInfo` 的映射。节点映射只在同一次观察有效。

以下代码展示需要由实际观察模块提供的接入方式，`latestObservation` 是观察模块持有的最新不可变映射，并非本模块提供的全局变量。

```kotlin
val resolver = AgentNodeResolver { observationId, nodeId ->
    latestObservation
        ?.takeIf { it.id == observationId }
        ?.nodesById
        ?.get(nodeId)
}
val executor = AgentActionExecutor(AndroidAgentActionBackend(resolver))
```

执行节点动作前会刷新原始节点的副本，并核对当前活动窗口、包名、节点标识与文本、可见性、可用性、面积以及输入框可编辑性。旧观察/节点失效时返回明确失败原因，核心调度应重新观察。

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
| STALE_NODE | 节点刷新失败、窗口变化或节点内容变化 |
| NODE_NOT_ACTIONABLE | 节点隐藏、禁用、无面积或不可输入 |
| SCREEN_UNAVAILABLE | 活动窗口根节点不可用 |
| OUT_OF_BOUNDS | 滑动/坐标超出范围 |
| PACKAGE_NOT_FOUND | 未知应用别名、不可见应用或没有启动 Activity |
| PERMISSION_DENIED | Android 拒绝操作 |
| ACTION_REJECTED | GKD 或无障碍动作返回失败 |
| EXECUTION_ERROR | 其他可恢复执行异常 |

核心调度将输入动作的成功结果转换为 JSON 后，可采用以下格式。

```json
{"success":true,"code":"SUCCESS","message":"Action completed or dispatched","elapsedMillis":18}
```

这表示底层接受了操作。页面是否发生变化、目标设置是否已经打开，交给核心调度模块在下一次观察后验证。

## 4. 测试与演示

测试位于以下两个文件，覆盖统一执行入口与 Android 适配逻辑。

- `gkd-app/src/androidHostTest/kotlin/li/gkd/app/agent/AgentActionExecutorTest.kt`：合法动作分发、非法输入拦截、失败码保留、异常归一化、等待取消、包名解析和滑动边界。模拟后端通过实际 `AgentActionExecutor` 入口执行。
- `gkd-app/src/androidHostTest/java/li/gkd/app/agent/AndroidAgentActionsTest.java`：通过 Robolectric 在 Android API 26 和 33 上调用实际 Java 适配类，验证当前观察编号、节点刷新副本、过期及失效节点、Unicode/空字符串输入、启动 Intent 和不存在应用的返回结果。

本地验证记录（2026-12-20）：

| 验证项目 | 结果 |
| --- | --- |
| Java 源文件 | 5 个生产 Java 文件通过 `javac --release 11`，使用 Android SDK 37 |
| 动作执行契约与模拟后端 | Gradle Android Host Test，6 项测试全部通过 |
| Java Android 适配逻辑 | Robolectric API 26 / 33，8 项测试全部通过；累计 14 项，0 失败、0 错误、0 跳过 |
| Android 协程适配层 | 通过实际仓库的 `:gkd-app:compileAndroidMain` 和 `:gkd-app:compileAndroidMainJavaWithJavac` |
| AIDL | 英文路径下重新生成 Debug、Release 的 8 个 Java 文件，严格 UTF-8 解码全部通过 |
| 完整 Android 项目编译 | `:gkd-android:assembleGkdDebug` 返回 `BUILD SUCCESSFUL` 并产出可安装 APK |
| 真机操作 | 测试时 ADB 未连接设备，Android Emulator 因宿主机硬件加速不可用而启动失败；设备验证留待首次联调 |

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

真机联调用一个无个人数据依赖的设置页场景：

1. 初始化无障碍服务并启用 Agent 运行模式。
2. 执行 `openApp("设置")`，短暂等待，再观察页面。
3. 在观察树中查找搜索入口，使用编号点击。
4. 重新观察输入框，输入“蓝牙”，再观察搜索结果。
5. 根据新的节点编号点击目标设置项，验证页面，通过返回结束任务。
6. 附加测试滑动、无效编号、超屏坐标和用户中断。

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
