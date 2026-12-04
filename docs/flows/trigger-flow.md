# 触发流（手动执行 / 自动调度 / 外部 API 触发）

## 这条流程是什么

入口有三种：手动 `POST /api/jobs/{id}/execute`、调度器 `JobScheduler`、外部 `POST /api/external/jobs/{id}/trigger`（站点 API Key）；落点 = 同一个执行入口 `JobExecutionService`。
功能页见 [`features/job-action-chain`](../features/job-action-chain/README.md) 的「三种入口」。

## 流程详解

### 时序图

```mermaid
sequenceDiagram
    participant USER as 实施工程师
    participant UI as 前端
    participant API as Controller
    participant EXEC as JobExecutionService
    participant EXT as ExternalTriggerService
    participant KEY as ApiKeyService
    participant ROUTE as direct:job-N
    participant DB as MySQL(job)

    USER->>UI: 点"执行"
    UI->>API: POST /api/jobs/{id}/execute
    API->>EXEC: execute(id,input)
    EXEC->>DB: selectById + 校验 status=1
    EXEC->>ROUTE: producer.requestBody("direct:job-N", input)
    ROUTE->>DB: finishRun 写 job_run + 回写 job.last_run_*
    ROUTE-->>EXEC: 成功/失败
    EXEC->>DB: selectById 回读（最近运行结果）
    EXEC-->>UI: 结果
    EXT->>KEY: 外部触发 trigger() → ApiKeyService.matches(siteId,key)
    KEY-->>EXT: 通过/拒绝
    EXT->>EXEC: execute(jobId,input)
    Note over ROUTE: 自动调度同样投 direct:job-N（回写路径一致）
```

### 逐环节代码走查

| 触发方式 | 程序入口 | 关键类/方法 | 数据形态 | 鉴权 | 同步/异步 |
|---|---|---|---|---|---|
| 手动执行 | `POST /api/jobs/{id}/execute` | `JobExecutionService.execute` | `Map` 入参 → `direct:job-N` | 无 | 同步等待 + 回读任务（回写由链路尾部 `finishRun` 统一完成） |
| 自动调度 | `JobScheduler.reconcile`（`service/JobScheduler`）按调度配置注册 | `reconcile` | 无入参 | 无 | Spring TaskScheduler 投递 `direct:job-N` |
| 外部触发 | `POST /api/external/jobs/{id}/trigger` | `ExternalTriggerService.trigger`→ `ApiKeyService.matches` | `Map` 入参体 | `X-API-Key` 与任务站点匹配 | 同步等待 |

`JobExecutionService.execute`：未启用抛 `JOB_NOT_ENABLED`；触发后回读任务返回（成功 `SUCCESS`、失败 `FAILED` +
最深异常信息由 `MessageHistoryService.finishRun` 经 `JobLastRunWriter` 统一回写，`rootMessage` 跳过 Camel 包装）。
触发层失败（如 `direct` 端点无消费者、运行尚未创建）时统一回写点不会执行，由 execute 兜底写 FAILED + 根因。
`ExternalTriggerService` 校验失败抛 `UNAUTHORIZED`。

> 外部触发链首边界：外部触发复用手动执行 `direct:job-<id>` 入口（`JobTrigger`），与链首动作种类无关——
> - **MQ_CONSUME 链首**：请求体充当一条**已解析消息**，从动作 2 开始执行（buildReplay 语义，不经过消息队列）；
> - **READ_SQL 链首**：与手动执行一致触发一次增量读（请求体不参与）；
> - **其他链首**（如 FIELD_MAP）：请求体作为链首输入进入动作链。
> 先决条件：任务已启用（status=1）+ `X-API-Key` 与任务站点匹配。边界 = 外部触发只驱动"一次执行"，不改变
> 链首的消费/读库形态。

## 怎么验证

造数命令、验证查询与期望结果见 [`verify.md`](verify.md)「七条流程一览」；这条流程的不直观判据见该文 §2。
