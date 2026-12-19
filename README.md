# AutoGKD

> **已归档 · Technical Spike · [从团队技术导览开始阅读](docs/prototype/README.md)**
>
> 本分支保存一次已结束的 Android Agent 可行性探索，仅供参考，不再开发功能。正式项目从干净的 `dev` 开始，不从这里派生，也不整体合并本分支。理解设计和限制后可按需复用局部成果。架构、模块边界和接口由小组共同决定。
>
> **Reference, not Dependency** · 下面保留原项目愿景。自动学习、修复规则和沉淀 Skills 在本原型中均未实现。

## 原项目愿景

AutoGKD 是 GKD 的增强分支，在原版基础上引入了Agent模式。支持自动学习添加规则，并在失效时更新维护。
在Agent模式下，AutoGKD可以替你自动化完成更多任务，并将其沉淀为Skills，使Agent在下一次以更少的token、更快的速度高效完成任务.

GKD 是一个基于[高级选择器](https://gkd.li/guide/selector)、[订阅规则](https://gkd.li/guide/subscription) 与[快照审查](https://github.com/gkd-kit/inspect)的自定义屏幕点击 Android 应用：通过自定义规则，在指定界面满足指定条件（如屏幕上存在特定文字）时，点击特定节点或位置，或执行其他操作。

## 免责声明

本项目遵循 [GPL-3.0](/LICENSE) 开源，仅供学习交流，禁止用于商业或非法用途。

本项目是 GKD 的独立增强分支，不代表原项目官方立场。如需了解原版 GKD，请访问 [gkd-kit/gkd](https://github.com/gkd-kit/gkd)。
