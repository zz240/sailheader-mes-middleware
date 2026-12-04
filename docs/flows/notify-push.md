# 同步 + 通知（读库 → 映射 → HTTP 推送 + MQ 发布）

## 这条流程是什么

入口 = `READ_SQL`；落点 = 同一条链上两个出站：`HTTP_CALL` 推 MES，`MQ_PUBLISH` 发通知队列。
对应业务场景 A2 / A3 的「同步 + 通知」变体，见 [`docking-scenarios-spec.md`](../design/docking-scenarios-spec.md) §4。

## 流程详解

### 时序图

```mermaid
sequenceDiagram
    participant SRC as timer/手动
    participant RG as RouteGenerator
    participant FM as JsonataFieldMapper
    participant MES as MES HTTP
    participant MQ as RabbitMQ(exchange)

    SRC->>RG: direct:job-N
    RG->>RG: READ_SQL → split 每行
    RG->>FM: FIELD_MAP.apply(context)
    FM-->>RG: 目标 Map
    par 双写
        RG->>MES: HTTP_CALL marshal().json().to(url)
        RG->>MQ: MQ_PUBLISH bodySourceStep → marshal().json() → spring-rabbitmq:<exchange>
    end
```

### 逐环节代码走查

| 环节 | 业务动作 | 入口（类 / 方法） | 关键类方法 | 数据形态变化 | 错误处理 |
|---|---|---|---|---|---|
| 读库 | 增量读 | READ_SQL（`RouteGenerator` `appendChain`） | 同北向 | 行 `Map` | — |
| 映射 | 字段映射 | FIELD_MAP（`ActionFragment`） | `JsonataRuleCompiler.compile` + `JsonataFieldMapper.apply` | 上下文 → 目标对象 | 失败→FAILED 消息步 |
| HTTP 推送 | 推 MES | HTTP_CALL（`ActionFragment`） | `marshal().json().to(url)` + `captureResponse`（`ReadWriteFragments`，先过成功条件断言（#148）再解析响应进 `context[本动作序号]`、消息体还原为请求体，#123/#126） | `Map`→JSON→HTTP；响应 → `context[序号]` | 非 2xx→FAILED 消息步；成功条件不满足→同上 |
| MQ 发布 | 发通知 | MQ_PUBLISH（`ActionFragment`） | `bodySourceStep` **必填**（发布哪一步的输出，通常 FIELD_MAP 序号）；`marshal().json()` → `spring-rabbitmq:<exchange>?routingKey=..&disableReplyTo=true` | `Map`→JSON→MQ | 失败→FAILED 消息步 |

`bodySourceStep`（`ActionFragment` MQ_PUBLISH 片段）显式取 `context[step]`——**不再有缺省推断**：
`MqPublishConfig.validate` 要求必填（>0），`ActionService.validateChain` 要求指向链中**存在的、序号更早**的动作；
片段内 `context[step]` 无输出（步骤未执行或被断点跳过）时**抛错中止**，宁可 FAILED 也不静默发布旧 body。
`MqPublishConfig.validate` 要求显式 `exchange`；`routingKey` 缺省回落 `queue`。

> 双写非原子：HTTP_CALL 与 MQ_PUBLISH 各自独立执行，**无分布式补偿/事务**（与 ADR-0003 一致）。
> 部分成功（如 HTTP 已发、MQ 发布失败）时，按失败消息步定位并断点重投，不会自动回滚已成功的推送。

## 怎么验证

造数命令、验证查询与期望结果见 [`verify.md`](verify.md)「七条流程一览」；这条流程的不直观判据见该文 §2。
