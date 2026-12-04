# 北向同步（客户 MySQL → 字段映射 → 推送 MES HTTP）

## 这条流程是什么

入口 = 链首 `READ_SQL`（按水位增量读）或 `MQ_CONSUME`；落点 = 出站 `HTTP_CALL` 推给 MES。
对应业务场景 A4 / A5 / A7，见 [`docking-scenarios-spec.md`](../design/docking-scenarios-spec.md) §4。

## 流程详解

### 时序图

```mermaid
sequenceDiagram
    participant SRC as timer/手动(direct:job-N)
    participant RG as RouteGenerator
    participant WS as WatermarkStore
    participant SQL as Camel sql(#dataSource)
    participant FM as JsonataFieldMapper
    participant MES as MES HTTP

    SRC->>RG: routeRegistry.enable 登记路由(routeId=job-N)，JobScheduler 依调度配置登记触发
    RG->>WS: readWatermark(job:N) → header lastId/lastRun
    SQL->>WS: 读水位
    SQL->>SQL: SELECT ... WHERE 列 > :#lastId
    RG->>SQL: computeMax(取 max(水位列))
    SQL->>SQL: split(body()) 每行 → 子 exchange
    loop 每行
        SQL->>FM: FIELD_MAP.apply(context) → $s_<step>
        FM-->>SQL: 目标 Map
        SQL->>MES: HTTP_CALL (composeUrl(base,path)) marshal().json().to(url)
    end
    RG->>WS: updateWatermark(newValue)
    MES-->>SQL: 响应（HTTP 状态）
```

### 逐环节代码走查

| 环节 | 业务动作 | 入口（类 / 方法） | 关键类方法 | 数据形态变化 | 错误处理 |
|---|---|---|---|---|---|
| 触发 | 自动调度/手动进主路由 | `RouteGenerator#buildPollingEntry` | `from("direct:job-N")`（自动触发由 `JobScheduler` 投递） | — | 路由级 `ErrorHandling#configure` |
| 读水位 | 取上次位置（进入循环前） | `ReadWriteFragments#prepareRead` | `WatermarkStore.get("job:N")` → property `edge.readWatermark`（epoch 毫秒/自增值） | 无 | TIMESTAMP 以任务时区格式化窗口下界 |
| 分批读 | keyset 分页逐批扫 | `appendChain`（`loopDoWhile` + `readBatch`，`RouteGenerator` + `ReadWriteFragments`） | `{watermark}` 谓词 + `ORDER BY col LIMIT batchSize`，经 `JdbcTemplate` 打到客户库（`#edge-ds-<id>` 池） | `List<Map>`（每批 ≤ batchSize） | 只读 SQL 校验（jobId 校验期） |
| 算新水位 | 取批内 max | `ReadSqlBatcher.newBatchWatermark` | SEQUENCE 取 max(id)；TIMESTAMP 取 max(updated_at) 转 epoch 毫秒（**不用墙钟 now**） | 批内进度 | — |
| 拆分 | 每行一子交换 | `split(bodyExpression())` | Camel split（循环内） | `List<Map>` → `Map` | — |
| 映射 | 源→目标 | FIELD_MAP（`ActionFragment` 那段片段） | `JsonataRuleCompiler.compile`+ `JsonataFieldMapper.apply` | 上下文 → 目标对象 | 编译失败→400；求值异常→FAILED 消息步 |
| 推送 | HTTP 出站 | HTTP_CALL（`ActionFragment` 那段片段） | `ReadWriteFragments#composeUrl`+ `marshal().json()` + `.to(url)` + `captureResponse`（`ReadWriteFragments`，先过成功条件断言（#148，不满足即失败且不写 context）再解析响应进 `context[本动作序号]`、消息体还原为请求体，#123/#126） | `Map`→JSON→HTTP；响应 → `context[序号]` | 非 2xx→抛异常→重试/FAILED 消息步；成功条件不满足→同上（错误信息含响应原文片段） |
| 水位回写 | **每批**成功后推进 | `updateWatermark`（split 结束后、循环内） | `WatermarkStore.put(批内水位)` | — | 批失败只丢该批：水位停在上一成功批，重跑补读 |

> 水位首跑语义：`watermark` 表无记录时按初始值 0 处理——SEQUENCE 读 `id > 0` 即**首次全量**（不会跳过首行），
> 成功后推进到本批 `max(id)`，之后按序前进；TIMESTAMP 同理（无记录按窗口起点）。

## 怎么验证

造数命令、验证查询与期望结果见 [`verify.md`](verify.md)「七条流程一览」；这条流程的不直观判据见该文 §2。
