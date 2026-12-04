# 数据模型（配置库与运行记录）

一句话：网关只维护一套 MySQL——**配置**（站点 / 数据源 / 任务 / 动作）、**运行记录**（运行 / 消息步）、**水位**与**映射样例**；客户库里的表不在这里，它们属于客户系统。

![数据模型](../diagrams/data-model.svg)

图源是 [`docs/diagrams/data-model.puml`](../diagrams/data-model.puml)，改动后按文件头那条命令重新生成 SVG。

## 八张表各自管什么

| 表 | 存什么 | 关键字段 | 谁写 |
|---|---|---|---|
| `site` | 一个现场：名称、时区、外部触发密钥 | `api_key` 存哈希，不存明文 | 站点页、`ApiKeyService` |
| `data_source` | 一个外部连接：库 / broker / HTTP 服务 | `type`、`address`、`addition`（按类型强类型化的其余配置） | 数据源页 |
| `job` | 一条同步流程，连它的调度、重试与最近运行摘要 | `status`（0 停用 / 1 启用）、`schedule_*`、`retry_count`、`last_run_*` | 任务页 |
| `job_action` | 任务里的动作，按序号执行 | `action_index`（任务内唯一）、`type`、`addition`（每种动作一份配置） | 任务页 |
| `job_run` | 一次触发 | `status`（RUNNING / SUCCESS / FAILED）、`input_snapshot`、起止时间 | 链路尾部的 `finishRun` |
| `message_step` | 一条消息穿过一个动作的结果，排障主战场 | `(run_id, message_id, step)` 唯一；`status`、`business_key`、两个快照、`attempt`、批次三列 | `StepLedger` 记账 |
| `mapping_sample` | 字段映射编辑器里**粘进来的**样例原文 | `(job_id, kind, ref_id)` 唯一：`kind` = SOURCE / TARGET，`ref_id` = 步骤号或写目标动作 id | 保存动作时 |
| `watermark` | 增量水位 | `job_key` = `job:<id>`，`wm_value` | 读库那批成功收尾时 |

V1 还建了 `po_order` / `po_receipt` 两张样例表，给联调与测试用，不是网关模型的一部分。

## 三条要记住的关系

1. **消息不是一张表。** 同一 `run_id` + `message_id` 的消息步按 `step` 排，就是一条消息的轨迹；拆分给子消息新的 `message_id`，合并产生一条信封消息。界面上「消息」这个维度就是按这两列分组的。
2. **批次是消息步上的三列**（`batch_id` / `batch_seq` / `parent_message_id`），不是消息的属性：同一条消息在不同动作上可以属于不同批号，所以分组键是「步骤号 + 批号」。
3. **水位按任务存**，`job_key` 是 `job:<id>`；只在整批成功后推进，失败时保持原值。

## 迁移与约束

- 建表与改表都在 `spike/src/main/resources/db/migration/`（Flyway，V1–V10）。V8 删 `mapping_history`，V9 删 `template`，V10 删 `job.direction`。
- 表内的唯一约束就是业务规则：`job_action(job_id, action_index)`、`message_step(run_id, message_id, step)`、`mapping_sample(job_id, kind, ref_id)`。
- 两个快照列是 `MEDIUMTEXT`，容量 16 MB；上限与代码里的容量闸同源（ADR-0015 / ADR-0017）。
