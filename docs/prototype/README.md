# AutoGKD 探索性原型导览

> **Reference, not Dependency** · 这次技术可行性探索已结束。`archive/agent-prototype` 仅供阅读和按需取材，不再开发功能。正式开发从干净的 `dev` 开始，不派生、不整体合并本分支。以下四个方向方便分工阅读，架构、职责和接口仍由小组共同讨论。

**手机上一个叫“保存”的按钮，电脑上的模型怎么找到它、点中它，又怎么知道真的存好了？** 原型解决了前两步的基本通信和操作问题。它能把屏幕变成带编号的文本，让脚本或模型选动作，执行后再读屏，也能在等待决策时停止。最后一步仍然开放。看到按钮消失，只能说明界面变了。

先读下面的一次任务，再按自己的方向选读一节即可。

| 你的方向 | 先读 | 读完应能解释 |
| --- | --- | --- |
| UI Observation & Compression | [从窗口到短文本](device.md#observation) | 为什么要保留没有动作的文字，以及编号如何对应真实节点 |
| Action Grounding & Execution | [从编号到真实操作](device.md#execution) | 过期目标如何被拒绝，什么时候只能说动作已发出 |
| Run Lifecycle & Control | [谁有权让下一步发生](run.md#lifecycle) | 网络失联、模型迟到和手机端停止分别由谁处理 |
| Agent Orchestration & Decision | [如何决定下一步](run.md#decision) | 模型看到了什么，为什么回放不能给任务判分 |

## 两端如何配合

**手机掌握真实界面和输入权限，电脑负责选择下一步。** 电脑上的命令行工具（CLI）由 Node.js 运行 TypeScript。它通过 Android 调试桥（ADB）转发端口，用带临时凭据的 HTTP 请求和手机通信。这里不需要打开 GKD 的 Desktop 预览窗口。脚本模式直接取动作，模型模式才把任务和观察发给配置的服务。

```mermaid
sequenceDiagram
    participant R as 电脑上的 Runner
    participant M as 脚本或模型
    participant D as 手机调试服务
    participant U as 目标应用
    R->>D: start 指定允许操作的应用
    D-->>R: 会话 ID
    R->>D: observe
    D->>U: 通过无障碍服务读活动窗口
    D-->>R: 观察 ID 和带编号的树
    loop 会话有效且还有步数
        R->>M: 请求下一步
        M-->>R: 动作或结束
        alt 收到动作且未取消
            R->>D: act 绑定当前观察 ID
            D->>U: 重新检查目标后操作并再读屏
            D-->>R: 动作状态和下一份观察
        else 决策结束或已取消
            Note over R: 退出循环并记录原因
        end
    end
    R->>D: 尝试 stop
```

图中省略了并行心跳和失败分支。以“在设置里打开网络页面”为例，下面用简化数据说明一次正常运行。

1. **接收任务。** `agentCommand` 附着到已打开的 GKD Debug 进程，启动或复用调试服务。用户给出允许操作的包名。若在桌面，可先发 `launch`。若已经在目标应用，可直接观察。
2. **选中目标。** 手机返回一行类似 `[4] Button "网络和互联网" click @0,120,900,240` 的文本。模型只需给出 `{"action":{"type":"click","node":4}}`。Runner 将本次观察的 ID 加到动作中。编号只在这份观察里有意义。
3. **执行并反馈。** 手机重新采集。若列表已刷新，可返回 `stale_target` 和新观察。若接受点击，等待界面变化并把新观察随 `executed` 返回。下一轮直接用这份观察，不再额外请求一次 `observe`。
4. **结束与验收。** 模型可返回 `{"finish":true}`。原型记录 `decision_finished`。历史测试另行检查新页面特有的文字，才有证据表明页面真的打开了。若任务是保存草稿，建议退回列表、重新打开并核对唯一内容。

## 哪些能力来自哪里

基线为上游 GKD [301e7e0a](https://github.com/gkd-kit/gkd/commit/301e7e0a)。归档前的 [dev 提交 0e8c530e](https://github.com/Akivian/AutoGKD/commit/0e8c530e) 只改了根 README。可以用 `git diff 0e8c530e..archive/agent-prototype -- gkd-app scripts/desktop` 聚焦这次原型的差异。

- **GKD 提供设备基础。** [原项目架构](../architecture.md) 解释应用、数据库和选择器。原有无障碍服务接收事件，[AndroidMatchHost](../../gkd-app/src/androidMain/kotlin/li/gkd/app/matching/AndroidMatchHost.kt) 结合订阅规则查询节点、执行动作。调试服务、认证、ADB 连接、节点读取和输入协调都已有实现。
- **原型加了一条由外部决策驱动的路径。** 它借用这些设备能力，增加观察和动作协议、压缩器、动作执行器、会话路由、通知状态及电脑端循环。会话要求关闭订阅匹配，避免两套逻辑同时操作。原型没有让模型自动写入 [订阅仓库](../../gkd-app/src/commonMain/kotlin/li/gkd/app/subscription/SubscriptionRepository.kt)。
- **Java 课程贡献需另行规划。** 手机和共享协议使用 Kotlin，电脑端使用 TypeScript，两端靠 JSON 交换数据。现有 Java 源码位于 `gkd-hidden-api`，是上游供编译使用的接口桩。本次没有新增 Java 业务代码。正式项目需按课程要求决定哪些算法由 Java 承担，以及如何实际调用和验收。

## 证据能支持哪些结论

| 证据等级 | 可以说什么 | 不能据此推断什么 |
| --- | --- | --- |
| 历史模拟器运行，2026-11-27 | 设置页启动、旧目标拒绝、滑动 → 等待 → 主页 → 再启动。模拟模型做两次决策，实际点击一次并核对下页文字。通知停止阻止迟到动作。联系人编辑框替换成功，未保存 | 真实大模型成功率、真机兼容性、联系人已写入 |
| 归档前工程调查，2026-12-19 | [压缩器测试](../../gkd-app/src/commonTest/kotlin/li/gkd/app/development/agent/UiTreeCompressorTest.kt) 2 项、[Runner 测试](../../scripts/desktop/lib/agent-runner.test.ts) 4 项通过。TS 类型检查和 Android 增量构建检查通过 | 完整 APK 重建、所有动作和超时分支均已跑过 |
| 已有代码，设备证据不足 | 长按、节点双向滚动、坐标点击、系统返回、复杂遮挡和租约到期有实现。真实模型请求代码可查 | 在不同厂商、输入法和网络条件下表现一致 |
| 部分实现 | 启动确认、动作后观察、重复停止、固定观察回放 | 通用任务验收、失败恢复或改变动作后的真实后果 |
| 愿景或旧计划 | 根 README 的规则学习、失效修复、Skills 复用。历史计划还包括三类任务各跑五轮 | 已有学习流水线、跑分结果或节省 token 的证据 |

历史模拟器结论来自当时冒烟脚本的断言和退出码 0 的运行输出。涉及设备的脚本、观察标识、原始日志和本机报告未随分支发布。上表按证据产生时间列示，归档没有重跑设备实验。

## 想复查时从哪里开始

在配置好项目工具链的归档副本中，以下两项测试无需设备和模型凭据。第二条为 Windows 示例。

```powershell
node --test scripts/desktop/lib/agent-runner.test.ts
.\gradlew.bat :gkd-app:jvmTest --tests "*UiTreeCompressorTest"
```

设备命令见 [Android Agent Harness](../../gkd-app/README.md#android-agent-harness)。使用隔离测试设备并遵守 [仓库设备检查约束](../../AGENTS.md)。先记录运行模式和开关，暂停自动化，核对无障碍服务、规则匹配关闭和停止通知，结束后恢复并核对改过的字段。`observe` 也可能输出屏幕正文。真实模型运行和模型回放都可能把内容发往外部，勿使用私人数据或提交完整轨迹。

## 怎样带走有用的部分

先保留**工程知识**，例如窗口会变、编号会过期、动作回执不能证明业务结果。再借鉴**设计思路**，例如派发前复查、取消后拒绝迟到结果。若要取用代码，先读各节末尾的依赖和反例，优先把旧经验变成可重复测试。两端部署方式、协议字段、动作集合、时间预算以及谁负责验收均留给团队决定。
