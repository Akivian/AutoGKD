# AutoGKD

**基于 [GKD](https://github.com/gkd-kit/gkd) 无障碍能力的 Android GUI Agent。**

[工作原理](#一次点击是怎样完成的) · [开发进度](#开发进度) · [运行测试](#运行测试) · [架构文档](docs/architecture.md) · [GPL-3.0](LICENSE)

AutoGKD 让语言模型根据手机当前显示的内容，逐步完成用户交给它的任务。Android 端负责读取界面、组织上下文、调用模型、校验并执行动作。每做一步，它都会重新观察页面，再决定下一步。

我们想验证一个问题：**如果手机能把可操作的目标、最近的失败和剩余预算讲清楚，小模型能否用更低的成本完成同样的任务？** 衡量标准是任务实际完成率和每个成功任务的成本。

> [!NOTE]
> 项目处于开发阶段。当前优先在测试应用中验证点击流程，尚未提供面向日常应用的通用 Agent 入口。设计上，任务循环在手机上运行，无需电脑常驻。使用远程模型时，推理仍需要网络连接。

## 一次点击是怎样完成的

假设你给出的任务是「点一次 Click target，确认计数变成 1」。下面是[测试应用](gkd-a11y-fixture/src/main/kotlin/li/gkd/a11y/fixture/FixtureActivity.kt)中的例子，节点编号仅作示意。

| 步骤 | 手机与模型之间发生了什么 |
| --- | --- |
| 观察 | 手机读取无障碍节点树，把按钮表示为 `[n1] Click target`。模型可以按编号选择按钮，无需猜测屏幕坐标。 |
| 决策 | 模型返回 `{"action":"click","nodeId":"n1"}`。手机校验 JSON、允许的动作和目标编号，并把动作绑定到本轮观察。 |
| 执行 | 手机在点击前重新核对目标。如果页面已切换，旧编号不能直接用来点击新页面上的同号按钮。 |
| 验证 | 再次观察页面，查找 `Clicked 1`。测试还会核对应用自己的 `agentClicks` 计数，确保只点击了一次。 |

这最后一步很重要。即使系统报告点击成功，页面也可能没有变化。只看动作返回值，就无法判断任务是否完成。

## 开发进度

| 模块 | 当前能力 | 进一步阅读 |
| --- | --- | --- |
| Observation | 压缩无障碍节点树，为本轮可点击目标编号，执行前复核目标 | [观察与目标复核](docs/agent-observation.md) |
| Harness | 调用兼容 OpenAI Chat Completions 的接口，校验模型决策，管理历史、纠错和停止条件 | [决策循环与模型协议](docs/agent-harness.md) |
| Action | 提供点击、长按、输入、返回、滑动、等待和启动应用七种执行能力 | [动作执行与设备联调](docs/agent-actions.md) |
| 运行控制 | 一次受理一个任务，提供进度、停止和结束状态，供页面接入 | [页面接入契约](docs/agent-run-contract.md) |

执行层支持七种动作，当前观察与执行的设备联调范围仅覆盖 **点击**。下一步是接通真实模型与设备会话，再逐步扩大任务范围。将成功的操作提炼为可复用的技能（Skills），以及自动维护失效规则，仍是后续研究方向。

### 模型每轮能看到什么

[PromptBuilder](gkd-app/src/androidMain/java/li/gkd/app/agent/harness/PromptBuilder.java) 每轮重新组装上下文，只放入任务目标、允许操作的应用和动作、当前页面、剩余预算，以及最近的动作摘要和工作记忆。上一页的完整节点树不会跟着对话逐轮累积。

每次动作结束后，[ExecutionHistory](gkd-app/src/androidMain/java/li/gkd/app/agent/harness/ExecutionHistory.java) 会记录执行反馈。如果连续三次点击同一目标，返回码相同，前台应用和页面节点树也都没变，下一轮会提醒模型换一种策略。第四次仍然如此，手机就会停止循环。

> [!IMPORTANT]
> 使用远程模型时，任务内容、界面文本和工作记忆可能离开设备。联调请使用无敏感信息的测试应用。按联调文档关闭 GKD 自动规则匹配，保留无障碍服务，避免两套机制同时操作页面。

## 运行测试

在已配置 Android SDK 和 JDK 的开发环境中，从仓库根目录运行 Agent 主机端测试。无需连接手机或提供模型 API Key。

**Windows · PowerShell**

```powershell
.\gradlew.bat :gkd-app:testAndroidHostTest --tests "li.gkd.app.agent.*"
```

**macOS / Linux**

```sh
./gradlew :gkd-app:testAndroidHostTest --tests 'li.gkd.app.agent.*'
```

从 [AgentRunnerTest](gkd-app/src/androidHostTest/kotlin/li/gkd/app/agent/harness/AgentRunnerTest.kt) 可以看到预设页面与模型响应如何驱动循环。要观察真实 Android 点击，请按[设备复验步骤](docs/agent-observation.md#复验)运行测试应用。该复验用应用计数验证点击效果，不调用远程模型。

## 致谢与许可

AutoGKD 基于 [gkd-kit/gkd](https://github.com/gkd-kit/gkd) 独立开发，沿用了 GKD 的无障碍服务、节点查询与动作执行能力。感谢 GKD 作者和贡献者。原项目的规则、选择器和订阅文档见 [gkd.li](https://gkd.li/)。

本项目采用 [GNU General Public License v3.0](LICENSE)。
