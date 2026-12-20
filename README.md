# AutoGKD

AutoGKD 是基于 [GKD](https://github.com/gkd-kit/gkd) 的 Android GUI Agent，用于根据自然语言指令自动操作手机应用。

它通过 Android 无障碍服务读取当前界面，让大语言模型选择下一步操作。手机校验并执行操作后，重新读取界面，检查结果。整个控制流程在手机上运行，无需电脑常驻。

> **开发中** · 目前已在测试应用中验证控件识别与点击。真实模型与设备的端到端联调仍在进行，暂未开放通用任务入口。

## 核心功能

| 模块 | 功能 |
| --- | --- |
| [界面观察](docs/agent-observation.md) | 从无障碍节点树提取可点击控件并编号，执行前重新核对目标 |
| [模型决策](docs/agent-harness.md) | 通过兼容 OpenAI Chat Completions 的接口调用模型，结合当前界面和操作历史选择动作 |
| [动作执行](docs/agent-actions.md) | 执行层支持点击、长按、输入、返回、滑动、等待和启动应用 |
| [任务控制](docs/agent-run-contract.md) | 限定目标应用、步数和时长，提供进度查询与停止接口 |

使用远程模型时，任务内容和界面文本可能发送给模型服务。请使用不含敏感信息的测试应用进行联调。

## 开发与测试

配置 JDK 和 Android SDK 后，在仓库根目录运行 Agent 主机端测试，无需手机或模型 API Key。

```sh
# macOS / Linux
./gradlew :gkd-app:testAndroidHostTest --tests "li.gkd.app.agent.*"

# Windows PowerShell
.\gradlew.bat :gkd-app:testAndroidHostTest --tests "li.gkd.app.agent.*"
```

[应用架构](docs/architecture.md) · [Android 设备联调](docs/agent-observation.md#复验) · [Desktop 开发](gkd-app/README.md)

## 致谢与许可

AutoGKD 基于 [gkd-kit/gkd](https://github.com/gkd-kit/gkd) 独立开发，感谢 GKD 作者和贡献者。本项目采用 [GPL-3.0](LICENSE)。
