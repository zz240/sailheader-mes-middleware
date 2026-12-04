# 已知缺口清单

> 只收两样东西：**今天做不到的**，和**已知会出错、但还没修的**。
> 判断一个需求能不能接、一个现场现象是 bug 还是已知边界，看这一份，不看别处。
>
> 维护规则：**不设状态列**。修好了就把那一行删掉——留着「已闭环」只会在半年后变成假信息。
> 每条至少带一个证据：代码位置、实测票号、或走查日期。
> 字段映射四种形态各自的实测结论留在 `docs/flows/field-mapping/` 各形态页里（和规则形状绑在一起），不在这里重复。

## 1. 能力边界：今天做不了

| 做不到 | 现状 | 证据 |
|---|---|---|
| 连接器只有四种 | `HTTP` / `MySQL` / `SQL Server` / `RabbitMQ`。Kafka、MQTT、OPC UA、SOAP、SFTP 都没有，新增一种要动枚举、配置类、片段、前端表单 | `model/DataSourceType` |
| 没有入站 HTTP 收数口 | 外部系统只能**主动触发任务**（请求体作链首输入），没有「网关监听一个路径收数据」这条路。设备/车间系统想直接 POST 进来，走 external trigger 或 MQ | `web/ExternalTriggerController` |
| HTTP 鉴权只有两种 | Bearer Token 与站点 API Key。云平台常见的 AK/SK 签名、双向 TLS 都没有 | `config/action/HttpCallConfig`、`service/ApiKeyService` |
| 删任务不删动作行 | `job_action` 没有外键级联，`JobService.delete` 只删任务与映射样例，动作行留在库里 | `service/JobService#delete`、`V1__init_schema.sql` |

## 2. 已知会出错，还没修

| 现象 | 触发条件 | 证据 |
|---|---|---|
| 框架级 4xx 被兜底成 500 | 端点写错或方法不支持时，兜底的 `@ExceptionHandler(Exception.class)` 抢先接住，返回 500 `INTERNAL_ERROR`。实测 `PUT /api/jobs/{id}/actions/{aid}`（正确端点是 `PUT /api/actions/{id}`）返回 500，语义应为 405 | `web/ApiExceptionHandler:43`；走查实测 |
| MQ 入口链的映射步重投会静默出空 | `MQ_CONSUME` 开头、映射规则 `sourceStep=1`（指向入口步）时重投：`context[1]` 必然缺失，映射步记 `SUCCESS` 但快照是空，下游写库报缺列 | 走查实测（2026-11，`reliability-flow` 原建议项） |
| 链首不是源动作的任务不记消息步 | 首动作是 `FIELD_MAP` / `HTTP_CALL` 这类时，跑完只有 `job_run`，一条 `message_step` 都没有，历史页看不到过程 | 走查实测（#135 写真机脚本时） |
| 消息步快照不支持 `java.time` | 源列是 MySQL `datetime`（JDBC 给 `LocalDateTime`）时，落快照当场抛 Java 8 date/time not supported | 走查实测（#135），未复测 |
| 拉取模型感知不到物理删除 | 源库硬删一行，水位推过之后再也不会被读到；同步是拉取式的，没有删除事件 | 走查（`northbound-sync`） |

## 3. 待定问题

定不下来的是这几条，卡在真实数据或对方接口上。

| 问题 | 影响 |
|---|---|
| 报工与设备点位的真实峰值（条/分、并发任务数） | 定 `batchSize` 与压测档位 |
| 客户实例的排序规则（中文大小写是否敏感） | 影响 `t_Item.FNumber` 这类键的比较行为，决定幂等键能不能直接用编码 |
| 明细级自增列要不要写进实施前置清单 | 「一份报告多行明细」的源表拿头级 id 当水位，会在批边界漏单（已实测，已开票 #124） |
| 标识解析接口的形状 | 用自建替身，还是对齐国家/行业二级节点；对齐就需要一份对方接口文档 |

## 4. 相关文档

- 每条能力的现状与用法：`docs/features/`
- 每条流程跑到哪些类：`docs/flows/`
- 一条业务场景怎么算跑对（含验收断言）：`docs/design/docking-scenarios-spec.md`
- 当初为什么这么选，包括**被否掉的方案**：`docs/adr/`
