# 数据流走查：一条流程跑到哪些类

> 本目录只回答一件事：**一条业务流程在代码里怎么跑**——从哪个入口进、经过哪些类、落到哪。
> 造数与验证在 [`verify.md`](verify.md)；今天做不到什么在 [`../design/known-gaps.md`](../design/known-gaps.md)；
> 功能怎么用见 `docs/features/`；当初为什么这么选见 `docs/adr/`；术语以 `GLOSSARY.md` 为准。

## 七条流程

| 流程 | 入口 | 落点 | 对应业务场景 / 功能页 | 文件 |
|---|---|---|---|---|
| 配置流 | 前端四个页面 + REST | 配置库；启用时才编译成路由 | 配置期，无业务场景；[features/config-ui](../features/config-ui/README.md) | [config-flow.md](config-flow.md) |
| 动作链编译 | 启用 / 配置变更 / 启动重载 | `RouteRegistry` 编成 Camel 路由并注册 | [features/job-action-chain](../features/job-action-chain/README.md) | [chain-compile-flow.md](chain-compile-flow.md) |
| 触发 | 手动 / 调度器 / 外部 API Key | 同一个执行入口 `JobExecutionService` | [features/job-action-chain](../features/job-action-chain/README.md) | [trigger-flow.md](trigger-flow.md) |
| 北向同步 | 链首 `READ_SQL` 或 `MQ_CONSUME` | 出站 `HTTP_CALL` 推给 MES | A4 / A5 / A7 | [northbound-sync.md](northbound-sync.md) |
| 南向同步 | `MQ_CONSUME`（只能链首） | `WRITE_UPSERT` 写客户表 | A2 / A3 | [southbound-sync.md](southbound-sync.md) |
| 同步 + 通知 | `READ_SQL` | 同链两个出站：`HTTP_CALL` + `MQ_PUBLISH` | A2 / A3 的变体 | [notify-push.md](notify-push.md) |
| 可靠性 | 任何一次运行失败 | `message_step` 记账 → 重跑任务 / 断点重投 | [features/reliability](../features/reliability/README.md) | [reliability-flow.md](reliability-flow.md) |

业务场景编号（A2/A3/A4/A5/A7）指 [`docking-scenarios-spec.md`](../design/docking-scenarios-spec.md) §4 那七条，带验收断言。

## 字段映射：按形态拆成四份

形态无关的共性——规则模型、编译与求值、两档校验与保存那道门——在总览里；四种形态各一份：

| 形态 | 规则形状 | 产物文件 |
|---|---|---|
| 总览 | 编辑器装配、两档校验、编译求值 | [field-mapping/README.md](field-mapping/README.md) |
| 标量行 | 一个目标字段一行 + 行级转换 | [field-mapping/scalar-row-mapping.md](field-mapping/scalar-row-mapping.md) |
| 数组 / 层级 | 数组行 + 子行相对路径 + 「外层」引用 | [field-mapping/array-mapping.md](field-mapping/array-mapping.md) |
| 拼接 / 片段 | 多段拼接 + 每段一个片段转换 | [field-mapping/concat-part-mapping.md](field-mapping/concat-part-mapping.md) |
| 手写表达式 | `mode=EXPRESSION` 整段 JSONata，跳过规则树校验 | [field-mapping/expression-mode.md](field-mapping/expression-mode.md) |

字段映射四种形态的造数留在各自的形态页里——造数内容和规则形状绑在一起，挪到总表反而看不懂。

旧编号（`C6` / `P6`–`P9` / `F1`）的对照在 [transform-flow.md](transform-flow.md)：它现在只做编号对照页，因为 ADR-0011 / ADR-0012 里引用的就是这些编号，干掉它历史引用就断了。

## 每份怎么写

七条主流程每份固定三段，缺哪段说明这份没写完：

1. **这条流程是什么**——入口、落点、对应哪个功能页或业务场景。三行以内。
2. **流程详解**——一张实现层时序图（参与方是类，不是角色）+ 逐环节表（环节 / 业务动作 / 入口类 / 关键方法 / 数据形态 / 错误处理）。
3. **怎么验证**——指到 [`verify.md`](verify.md)，不在这里重抄命令。

字段映射那四份形态页多留两节：`测试数据与造数指导` 和 `验证操作`（造数和规则形状绑在一起），末尾是 `实测结论` 而不是 `怎么验证`。

代码引用写符号不写行号：Java 写 `类名#方法名`，前端写模块名。行号只留给入口，每份最多两处并标「（入口）」。这条已经在 `docs/README.md` 的「约定」里，之前没执行，现在按它来。

## 走查发现的缺口去哪

不写「建议表」。走查发现的、代码里看不出来的事实，分三种去处：

- 今天做不到的、已知会出错的 → [`../design/known-gaps.md`](../design/known-gaps.md) 加一行，带证据；
- 这个形态专属的实测行为 → 留在这份的「实测结论」小节，**闭环了就删掉那一行**；
- 要动手改的 → GitHub issue（`docs/agents/issue-tracker.md`）。

留「已闭环」在文档里，半年后它就会变成一条假信息——闭环了就是代码事实，不需要文档再记一遍。

## 走查之后

- 业务 / 产品想法 → 先用 `grilling` 磨清，结论留纸面，由用户拍板；
- 原始问题 / 缺陷 → 建 issue（`docs/agents/issue-tracker.md`）；
- 设计 / 架构变化 → `domain-modeling` 记 ADR；方向性变化补 `Superseded` / `Amended`；
- 复杂故障 → `diagnosing-bugs`；
- 文档偏差 → `docs/agents/doc-maintenance.md` 的「改完五步」；
- 真要动手 → `tdd` 写测试，`code-review` 评审。

## 读序

1. `GLOSSARY.md` — 领域词汇；
2. `docs/user-guide.md` — 照着配一条链；
3. `docs/features/*/README.md` — 各功能现在什么样；
4. 本目录 — 要改代码时看这条流程跑到哪；
5. `docs/adr/*.md` — 当初为什么这么选。
