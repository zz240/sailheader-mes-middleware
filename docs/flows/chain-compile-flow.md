# 动作链编译流（配置 → 校验 → 片段组合成 Camel 路由；含拆分 / 合并 / 还原）

## 这条流程是什么

入口 = 启用、配置变更、启动重载；落点 = `RouteRegistry` 把动作链编译成 Camel 路由并注册。
动作种类与各自的字段见 [`action-chain-design.md`](../action-chain-design.md) §1；功能页见 [`features/job-action-chain`](../features/job-action-chain/README.md)。

## 流程详解

### 时序图

```mermaid
sequenceDiagram
    participant UI as 任务页
    participant API as JobController/ActionController
    participant CHK as ChainConsistencyValidator
    participant GEN as RouteGenerator
    participant REG as RouteRegistry/RouteLifecycle
    participant CAMEL as CamelContext
    participant DB as MySQL(配置表)

    UI->>API: PUT /api/jobs/{id}/status {status:1}
    API->>CHK: 链一致性判据（同一份三处共用）
    CHK-->>API: 通过 / errors（400）
    API->>REG: RouteRegistry.enable(job)
    REG->>DB: 读 job + job_action（按序号）
    REG->>GEN: build(job, actions)
    GEN->>GEN: 判入口：链首 MQ_CONSUME → 消费入口；否则直连/定时 + 重放
    loop 每个动作（按序号）
        GEN->>GEN: appendFragment(种类) / 基数变化走 appendSplit·appendAggregatePack·appendRestore
    end
    GEN-->>REG: List<RouteBuilder>
    REG->>CAMEL: addRoutes / removeRoute
    CAMEL-->>UI: 启停结果（失败则停用 + 写 job.lastError）
```

### 逐环节代码走查

| 环节 | 业务动作 | 入口（类 / 方法） | 关键类方法 | 数据形态变化 | 错误处理 |
|---|---|---|---|---|---|
| 链一致性判据 | 写时 / `/validate` / 启用前三处共用一份判据 | `ChainConsistencyValidator` | `ChainConsistencyValidator`（MQ_CONSUME 只能链首且最多一个、最多一个带水位 READ_SQL、序号唯一、`sourceStep` 必须存在且更早、还原档要求上游有合并） | 动作列表 → errors / warnings | 写时 400；`/validate` 进 errors 阻断启用；启用前拒绝注册 |
| 入口判定 | 选哪种入口 | `RouteGenerator#build` | `buildPollingEntry`、`buildConsumerEntry`、`buildReplay`、`buildResumeRoute` | 动作 + 任务 → `RouteBuilder` 列表 | 一条链最多一个 `MQ_CONSUME`（只能在链首） |
| 片段组合 | 按动作种类逐段追加 | `RouteGenerator#appendChain` | `ActionFragment`（`append`，每种动作一段）；每种动作一个 `ActionConfig` record | 有序动作 → 一条 Camel 路由；动作输出写 exchange 属性 `edge.context`（键 = 动作序号，`0` = 任务输入） | 配置解析失败在建路由时抛错 → 由启用闸口拦截 |
| 拆分档（1→N） | 把一片数组摊成 N 条消息 | `SplitFragment#appendSplit` | `resolveSplitSource`、`ElementMessageFactory`（消息标识 / 业务键 / 父消息标识 / 外层字段继承） | 父消息 → N 条子消息（新批号 + 批内序号）；本步自己记一行 | 来源取不出数组 / 路径断了 → 该步**显式失败**，不静默拆出 0 条 |
| 合并档（N→1） | 攒住一批打成一条报文 | `AggregateFragment#appendAggregateCollect`、`appendAggregatePack` | `takeBatch`；攒批边界 = 上游读取批读完那一刻（不做条数阈值 / 超时） | 一批消息 → 一条报文 `{"<bodyField>":[…]}`；`edge.batchManifest` 挂属性、不进报文 | 凑不满立即失败、绝不发半批；空批 / 整批被续投跳过时挂 `edge.batchEmpty`，后面连出站都不跑 |
| 还原档（1→N） | 按业务键把响应摊回原来那几条 | `RestoreFragment#appendRestore` | `restoreCarrier` | 整批响应 → 每条消息自己那一份（沿用原消息标识与批号，**不换号**） | 响应里有一条配不上 → 整批失败（同成同败） |
| 失败恢复 | 整批重走（**重跑任务**） | 无专用路由：`RouteGenerator.appendChain` 收尾（水位提交挂在一批全部完成之后） | 水位不推进即整批重读重发；链上**没有合并**时单条仍走断点重投（`direct:job-<id>-resume`），有合并时整条链拒绝重投 | 目标端会再收到一次该批请求 | 与「至少一次 + 目标端按业务键幂等」一致（#147 已删除「重发这一批」那条只发请求、不跑下游的路径） |
| 消息步 / 运行簿记 | 记一行、算耗时与尝试次数 | `StepLedger` | `beginStep` / `settleStepDuration` / `stepDuration` / `attemptsOnSuccess` / `recordSuccessStep` / `recordFailure` / `finishRun` / `context` | exchange 现场 → `message_step` 与 `job_run` 两行 | 未创建消息时不记步 |
| 错误处理与重试 | 全链失败面 | `ErrorHandling#configure` | `onException` + `maximumRedeliveries`/`redeliveryDelay`（取任务上的 `retryCount`/`backoffMs`）、`onExceptionOccurred` → 自计数、`handled` 策略 | 失败步写 `message_step`（`attempt` = 总投递次数）+ 运行标 FAILED | 消费主路由 `handled=true`；重放 / 轮询 / 断点 / 打包重发 `handled=false`（异常抛回调用方） |
| 水位提交 | 读库那一段的收尾 | `ReadWriteFragments#updateWatermark` | 水位只在**整批成功**时推进 | 水位表游标前移 | 失败整批重读（至少一次） |
| 生命周期 | 注册 / 摘除 / 重建 | `RouteRegistry`、`RouteLifecycle` | 启用注册、停用移除、启动重载、动作变更自动重建 | 配置变更 → 路由重建 | 启用 / 重建失败 → 自动停用 + 摘路由与调度 + 写 `job.lastError` |

### 基数变化动作在链上怎么串（这一段最容易读错）

```text
读库（这一批 N 行）─ 拆分(1→N) ─ N 条 ─ 合并(N→1) ─ 1 条整批报文 ─ HTTP_CALL / MQ_PUBLISH ─ 还原(1→N) ─ N 条 ─ WRITE_UPSERT
```

三条口径（全部见 `docs/action-chain-design.md` §1.1，都是**刻意设计**）：

- **批号只在基数变化动作上转手**：拆分档现生成新号发给子消息，合并再转一次手；**还原档不换号**（它是把这一批还原回成员，不是新的一批）。
- **合并那一行记的是「整批 → 打包报文」**：打包出来的那一条消息在合并动作上记一行（输入整批、输出打包报文）；出站与还原各按**消息粒度**记行——**不再有**用 `batch:<批号>` 承载整份请求与响应的"摘要行"（它为"单独重发某一批"服务，#147 已删除那条路径）。
- **失败恢复统一为「重跑任务」**：一批里任何一步失败时水位都不推进（水位提交挂在一批全部完成之后），重跑即从未完成的那一批整批重走（含下游的拆分/还原与写回）；目标端会再收到一次该批请求，与「至少一次 + 目标端按业务键幂等」一致（#147）。
- **片段按层数记账**：读库那层是 `loopDoWhile`，拆分与还原各开一层 `split`；每开一层收尾要 `end()` 一次，且**由内到外**（Camel 的 `end()` 在循环体内只往外退一层，嵌套时只退一次会拿到外层那个 split，路由直接建不起来）。

## 怎么验证

造数命令、验证查询与期望结果见 [`verify.md`](verify.md)「七条流程一览」；这条流程的不直观判据见该文 §2。
