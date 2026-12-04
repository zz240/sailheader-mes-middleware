# 南向同步（RabbitMQ 订阅 → 字段映射 → 幂等 upsert 客户 MySQL）

## 这条流程是什么

入口 = `MQ_CONSUME`（只能作链首）；落点 = `WRITE_UPSERT` 按业务键 upsert 客户表（示例 `po_receipt`，键 `order_no`）。
对应业务场景 A2 / A3，见 [`docking-scenarios-spec.md`](../design/docking-scenarios-spec.md) §4。

## 流程详解

### 时序图

```mermaid
sequenceDiagram
    participant PUB as 发布方(tools/mq-publish.ps1)
    participant MQ as RabbitMQ(mes.to.edge)
    participant RG as buildConsumerEntry
    participant FM as JsonataFieldMapper
    participant JDBC as JdbcTemplate
    participant DB as MySQL(po_receipt)

    PUB->>MQ: 发布 {"orderNo":"MO-1001",...}
    MQ->>RG: spring-rabbitmq:<exchange>?exchangeType=<t>&queues=mes.to.edge
    RG->>RG: unmarshal().json() + 存 context[1]
    RG->>FM: FIELD_MAP.apply(context)
    FM-->>RG: 目标 Map
    RG->>JDBC: upsert(table, idempotencyKey)
    JDBC->>DB: insert ... on duplicate key update
    Note over RG: handled=true（失败后消费侧不重投队列）
```

### 逐环节代码走查

| 环节 | 业务动作 | 入口（类 / 方法） | 关键类方法 | 数据形态变化 | 错误处理 |
|---|---|---|---|---|---|
| 消费 | 订阅队列 | `RouteGenerator#buildConsumerEntry` | `from("spring-rabbitmq:<exchange>?exchangeType=<t>&queues=..&routingKey=<rk>&autoDeclare=true")`（缺省=数据源名/direct/queue，ADR-0010） | JSON 串 → `unmarshal().json()` → `Map` | `handled=true`（失败后不重投队列） |
| 保真 | 存消息体 | 入口 process（`RouteGenerator`） | `context[1]` | 消息体 → 上下文 | — |
| 映射 | 字段映射 | FIELD_MAP（`ActionFragment` 那段片段） | `JsonataRuleCompiler.compile` + `JsonataFieldMapper.apply` | `Map` → 目标对象 | 求值失败→FAILED 消息步 |
| 写库 | 幂等 upsert | WRITE_UPSERT（`ActionFragment` 那段片段，`upsert` 在 `ReadWriteFragments`） | `insert into <table> (...) values (?) on duplicate key update ...`（`jdbcTemplate.update`，`ReadWriteFragments`） | `Map` → JDBC | 失败→重试/FAILED 消息步 |

约束：一条链最多一个 `MQ_CONSUME`（链首）+ 最多一个带水位的 `READ_SQL`；写动作时由 `ActionService#validateChain` 拦，点校验与启用前共用 `ChainConsistencyValidator` 的同一份判据。


## 怎么验证

造数命令、验证查询与期望结果见 [`verify.md`](verify.md)「七条流程一览」；这条流程的不直观判据见该文 §2。
