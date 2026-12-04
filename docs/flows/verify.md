# 验证手册：造一条数据，看它跑没跑对

> 这里只回答一件事：**怎么造数、在哪看、看到什么算对**。
> 每条流程的实现在 `docs/flows/<流程>.md`；字段映射四种形态的造数留在各自的形态页里（和规则形状绑在一起，挪出来反而看不懂）。

## 0. 公共前置

| 项 | 值 |
|---|---|
| 后端 | `:8080` 在跑，任务已启用（`PUT /api/jobs/{id}/status {"status":1}`） |
| 配置库 | MySQL `:3306/edge_gateway`，`gateway/gateway`，Flyway 启动时迁移到 V10 |
| MQ | RabbitMQ `:5672`，`guest/guest`；管理台 `:15672` |
| 造数脚本 | `tools/mq-publish.ps1 -Queue <队列> -PayloadFile <json>`、`node tools/mock-9099.cjs`（HTTP 替身，9099） |
| 触发一次 | `curl -X POST http://localhost:8080/api/jobs/{id}/execute -H "Content-Type: application/json" -d '{}'` |
| 看证据 | `GET /api/history/runs`、`GET /api/history/steps`；或直查 `job_run` / `message_step` |

## 1. 七条流程一览

| 流程 | 前置 | 造数 | 验证 | 期望 |
|---|---|---|---|---|
| 配置流 | MySQL；HTTP 数据源指向 9099 或任意可达地址 | `POST /api/data-sources`、`POST /api/jobs`、`POST /api/jobs/{id}/actions` | 201/200 + 列表可见；`POST /api/jobs/{id}/validate` | 缺必填→400 且 `message` 指到字段；未知键→`未知字段: foo`；同站点重名→409 |
| 北向同步 | `po_order` 有种子行（`V1__init_schema.sql`）；9099 替身在跑 | 启用后 `POST /api/jobs/{id}/execute` | `GET /mock/mes/received` | 收到 `{"sheet_no":"PO-2026-001","vendor_code":"V001","sheet_date":"2026-08-14","status":1}`；`%TEMP%\edge-mock\bom-mock.log` 有请求记录 |
| 南向同步 | RabbitMQ；客户表 `po_receipt`（`order_no` 唯一） | `tools/mq-publish.ps1 -Queue mes.to.edge -PayloadFile <json>`，体 `{"orderNo":"MO-1001","material":"M-9","qty":10}` | `select * from po_receipt` | 一行，`order_no='MO-1001'`；重复发同 `orderNo` 仍是一行 |
| 同步 + 通知 | 同北向，另加已声明的通知队列（如 `edge.notify`） | 同北向触发 | 9099 的 `/mock/mes/received` + 消费 `edge.notify` | 两处内容一致；`MQ_PUBLISH` 的 exchange 写错→消息步 `FAILED` |
| 触发 | 任务已启用；站点已生成 API Key | 手动：`POST /api/jobs/{id}/execute`；外部：`POST /api/external/jobs/{id}/trigger` 带 `X-API-Key` | 响应体 + 任务列表「最近状态」 | 成功→`SUCCESS`；任务停用时手动→`JOB_NOT_ENABLED`；错/缺 Key→401 `UNAUTHORIZED`；定时→按调度更新 `lastRunStatus` |
| 动作链编译 | 无（只要配置库） | 配一条含 `ONE_TO_MANY` / `AGGREGATE` 的链，字段见各自 config record | 保存 / `POST /api/jobs/{id}/validate` / 启用三处 | 拆分档填 `resultKeyField`→400「未知字段」；还原档而没有上游合并→三处都拦；`sourceStep` 指向更晚或不存在的动作→三处都拦 |
| 可靠性 | 能制造可控失败（目标不可达 / 非法消息） | 见 §2 的三条判据 | `message_step` / `job_run` / `GET /api/history/steps` | 失败步 `FAILED`、水位不推进、重投成功后原步 `REDELIVERED` |

## 2. 三个不直观的判据

**重试到底有没有发生。** 任务配 `retryCount=2`、`backoffMs=300`，手动跑一个必失败的步：落库消息步的 `attempt` 应为 **3**（总尝试次数，含首跑），旁证是 `execute` 耗时 ≈ `retryCount × backoffMs`，日志里每次失败一行 `Failed delivery ... On delivery attempt: N`、耗尽一行 `Exhausted after delivery attempt: N`。

**重投后映射结果是不是真的接着上游。** 造 `READ_SQL(1) → FIELD_MAP(2, sourceStep=1) → HTTP_CALL(3)`，令 3 失败、修好依赖后重投，然后查新运行的第 2 步：

```sql
select step, status, data_snapshot from message_step where run_id = <重投产生的新 run_id> order by step;
```

第 2 步的 `data_snapshot` 非空且与首次执行一致，才算上游快照回填成功（走的是 `edge.resumeContext`）。为空就是那个已知缺口，见 `docs/design/known-gaps.md`。

**合并/拆分时批号怎么转手。** 批号是「这几条在某一步上是一批」的唯一权威：

```sql
select run_id, step, message_id, status, batch_id, batch_seq, parent_message_id
from message_step where run_id = <那次运行> order by step, batch_seq;
```

拆分档与合并各换一次号，还原档不换号。口径见 `GLOSSARY.md` 的「批次」与 ADR-0017。

## 3. 真机与页面级

| 层 | 怎么跑 | 说明 |
|---|---|---|
| 后端单测 | `pwsh -File tools/run-tests.ps1 <类名>` | H2 内存库（`spike/src/test/resources/schema.sql`），不需要 MySQL / RabbitMQ |
| 后端单测（直接 maven） | `D:\workspace\programs\edge-gateway\.tools\apache-maven-3.9.9\bin\mvn.cmd -o -B test -Dtest=<类名>` | maven 不在 PATH 上；`-o` 离线可用 |
| 真机链路 | `pwsh tools/shadow-site/verify-scenario.ps1`、`verify-b1.ps1`、`verify-split-140.ps1` | 影子站点；拓扑与数据模型见 `docs/design/docking-scenarios-spec.md` §2，跑法见 `tools/shadow-site/README.md` |
| 页面级 | `node tools/ui/*.cjs` | Playwright；跑法见 `tools/ui/README.md` |
