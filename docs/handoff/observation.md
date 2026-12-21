# Observation · 多动作目标与同帧复核

先读 [L5 共同契约](README.md) 和 [观察协议](../agent-observation.md)。负责人 HwF01。

## 当前交付

[#9](https://github.com/Akivian/AutoGKD/pull/9) 交付状态、分组、截断与只读 targets。保留普通 CLICK 的文本兼容。checked 未知不能当作关闭，selected 单独表达，父子互不推断。子详情按先序表达相对深度，null 标签是分组，空字符串是无标签状态。非独立子状态不分配编号。独立禁用控件只展示。原始根边界可为负，由 Android 会话裁剪。

## 下一批 · 单独 PR

1. 先给 Harness、Action 一份真实压缩输出、结构化样例和最小 Resolver 差异。TargetInfo 增量表达只读 actions 集合，限节点动作 CLICK、INPUT、LONG_PRESS。具体类型与文本格式一起确认，不创建重复动作枚举。
2. 先做包边界、可见性、密码过滤与目标消歧，再按节点实际能力编号。支持多动作的同一目标只占一个编号。可编辑但不可点击、只能长按的节点也应纳入候选。动作能力需有设备依据，不从标签推断。无目标编号的 BACK、WAIT、SWIPE、OPEN_APP 不塞进 targets。
3. modelText、targets、nodeIds 来自同一帧和最终预算，键集合一致。被裁掉或受保护的内容不能通过其他字段恢复。结构化快照不得持有 Android 节点。只报告设备能力，不读取用户权限。
4. Resolver 与 Action 共同确认动作适用性复核，不能用 CLICK 条件拒绝合法的仅输入目标。动作能力、关键状态或目标身份变化时旧请求失败。新帧、显式失效或服务重连后不可复用旧编号。

建议样例，展示格式待双方确认

```text
[1] click,input "搜索框"
[2] click "搜索"
[3] long_press "更多"
```

## 验收

在 #9 的状态与预算测试上增加上述三类节点、仅输入、禁用与密码、重复标签、截断、旧帧复核。测试动作能力变化但标签不变的情况。运行 `./gradlew.bat :gkd-app:testAndroidHostTest --tests "li.gkd.app.agent.*"`。向 Action 提供可复现的真实 Resolver 样例，独立列出主机与设备证据。
