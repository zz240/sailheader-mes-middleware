# 可靠性流（失败即停 / 重试退避 / 消息历史 / 断点重投）

> **引用口径（2026-11-15 起）**：本文只写类名/模块名，不写行号——行号会随代码漂移，而且失效时不报错。要定位按类名搜。入口两个：`JobScheduler`（什么时候跑）、`ErrorHandling`（怎么判失败）。有合并的链上断点重投在入口就被拒（2026-11-29 起），恢复只能重跑任务；本文其余提到断点重投处都指没有合并的链。

## 这条流程是什么

入口 = 任何一次运行失败；落点 = `message_step` 记账 → 重试退避 → 失败后的「重跑任务」或「断点重投」。
功能页见 [`features/reliability`](../features/reliability/README.md)。

## 流程详解

### 时序图

```mermaid
sequenceDiagram
    participant SRC as 触发源(手动/定时/MQ)
    participant ROUTE as Camel 路由(direct/timer/consumer/resume)
    participant EH as RouteGenerator.onException
    participant MH as MessageHistoryService
    participant DB as MySQL(job_run / message_step / job)
    participant UI as 前端(消息历史页)

    SRC->>ROUTE: 投递输入(direct:job-N / timer / queue)
    Note over ROUTE: beginRun 写入 job_run(RUNNING)；每条消息 beginMessage 生成 messageId + businessKey
    ROUTE->>MH: recordSuccess(runId, messageId, step, actionName, input, data, businessKey)
    ROUTE->>EH: 动作抛异常 → 失败即停
    EH->>EH: maximumRedeliveries=retryCount 次退避重试
    EH->>MH: recordFailure + finishRun(FAILED)
    MH->>DB: insert/update message_step(FAILED) + job_run(FAILED) + job(last_run_status/at/error)
    Note over MH,DB: 每次运行结束（成功/失败/重投）都统一回写任务最近运行结果（#88；重复 finish 幂等，不改写已完成运行）
    UI->>MH: GET /api/history/steps?status=FAILED&page&size (分页/按业务键等过滤)
    MH->>DB: selectPage(message_step)
    DB-->>UI: { total, records }
    UI->>MH: POST /api/history/steps/{id}/redeliver
    MH->>DB: selectById + 解析 inputSnapshot
    MH->>DB: 查 (runId, messageId) 下 step < resumeFrom 且 SUCCESS 的消息步
    MH->>ROUTE: 投递 direct:job-N-resume (body=该步输入, RESUME_FROM=该步序号, RESUME_CONTEXT=上游各步 data_snapshot)
    Note over ROUTE: 先回填 context[各上游步]，再从该动作按该步数据重放（跳过更早步骤）
    ROUTE-->>MH: 成功 / 失败
    MH->>DB: 成功则原消息步 → REDELIVERED
```

### 逐环节代码走查

**① 触发执行（任务入口）**

- 入口：`RouteGenerator.build` 按链首分派——`MQ_CONSUME` → `buildConsumerEntry`；其余 → `buildPollingEntry`；
  手动执行/重放 → `buildReplay`；断点重投 → `buildResumeRoute`（每条任务都会生成 `direct:job-<id>-resume`）；
- 每个入口在 route 首部 `beginRun`（写 `job_run`，状态 `RUNNING`）并置 `edge.runId`；`MQ_CONSUME`/重放/断点入口
  再 `beginMessage`（生成 `messageId`、提取 `businessKey`、置 `edge.stepInput`）；
- 手动执行走 `JobExecutionService.execute`（`direct:job-<id>` 同步等待），执行完**回读**任务返回给调用方；
  最近运行结果不再由它自己计算，而是由链路尾部 `finishRun` 统一回写（见下）。

**①-2 任务串行（[#146](https://github.com/zz240/sailheader-mes-middleware/issues/146)，已落地）**

- 口径：**同一个任务同一时刻最多一个运行**。已有运行时，后续触发一律跳过并明确告知，不排队。
- 判据（实现）：进程内的运行中集合 `JobRunGuard`——`tryAcquire(jobId, origin)`
  拿占用凭据（`putIfAbsent` 一次判定与占位），`finally` 里 `release(handle)`（两参 `remove`，只放自己那一次）。
  **不查** `job_run` 里有没有 `RUNNING` 行：进程被强杀时那一行永久停留，任务将再也无法触发。
- 四个触发入口都取了这道占用：手动执行（`JobExecutionService.execute`，`JobExecutionService`）、
  外部 API Key 触发（复用同一个方法，只是来源标为 `external`）、定时调度
  （`JobScheduler.fire`，`JobScheduler`）、断点重投与重跑任务
  （`HistoryController` 的重投入口 + 任务执行入口，重投会再开一次运行）。
- 响应契约：四个 HTTP 入口在已有运行时返回 `409` + 业务码 `JOB_ALREADY_RUNNING`（文案「任务正在执行，请稍后再试」），
  信封沿用 `ApiExceptionHandler`；前端手动执行按**提示**展示（`JobsView.vue`），不当失败告警。调度触发只记一条日志，
  不产生运行行、不改任务状态。
- 跳过日志（四个入口都写，`JobRunGuard.describe`）：格式 `任务已有运行，跳过本次触发/调度触发/重投：job=7 origin=manual
  run=2837 startedAt=…`。其中运行的标识由 `StepLedger.beginRun` 在运行行建好后回填给占用凭据
  （`JobRunGuard.bindRun`，簿记层是单例、手上没有凭据，故借本线程的凭据把「我这次」认出来），
  所以**被拒绝的那一方一定能读到已经跑起来的那次运行**；回填要求与触发同线程，改到线程池上会退化成 `run=-`，判据不受影响。
- 排期口径：间隔档 `scheduleAtFixedRate` → `JobScheduler#scheduleWithFixedDelay`，
  固定延迟天然保证「上一次结束后再等间隔」；cron 档（每天/每周）不变。
- 缺口证据（落地前实测，留作回归对照）：`job_run` 中同一任务时间区间重叠的运行共 **6 对**
  （job 2 一对重叠 4 秒；job 99 五对各 1 秒）。代价按并发数成倍放大：重复发送、`message_step` 写入成倍、
  内存与连接池占用成倍、水位推进顺序不确定。
- 已知限制：互斥只在单进程内有效；多实例部署时两个网关进程各持一份集合，仍可能并发，届时需改为数据库锁。
- 真机验收（本机单实例，2026-10-13 / 10-14 两轮，脚本在 `tools/shadow-site/`，均为自建夹具、跑完删掉）：
  - **手动执行并发**（`verify-146-serial.ps1`，17/17）：第一次运行期间第二次 `POST /api/jobs/{id}/execute` → `409` +
    `JOB_ALREADY_RUNNING` + 文案一致，`job_run` 只多一行；桩端点日志显示被跳过的那次**没有发出下游请求**；
    跳过日志带上了当前运行的标识，实测为
    `任务已有运行，跳过本次触发：job=251 origin=manual run=3137 startedAt=2026-10-14T10:57:31.989`。
  - **外部触发共用占用表**（同上）：外部 API Key 触发运行期间的手动执行同样 `409`；三条成功运行 = 桩端点三次请求。
  - **调度到点跳过**（`verify-146-schedule.ps1`，9/9）：间隔 1 分钟的任务在到点时正在手动运行，`job_run` 未多行，
    日志有一条 `JobScheduler` 的「跳过本次调度触发」，并**跨线程**读到了占用凭据上的回填值
    （`job=252 origin=manual run=3140`——占用由 HTTP 线程取、由调度线程读）；下一次到点照常执行
    （证明 `scheduleWithFixedDelay` 没改坏）。
  - **重投入口**（`verify-146-redeliver.ps1`，17/17）：自建 `READ_SQL → HTTP_CALL(恒 500)` 链造出真实的失败消息步，
    在其所属任务再次运行期间调 `POST /api/history/steps/{id}/redeliver`
    → `409` + `JOB_ALREADY_RUNNING`，跳过日志带 runId；被拒后那条消息步仍是 `FAILED`、运行行没有增加
    （跳过没有副作用），空闲后重投不再 `409`。失败恢复的另一半是**重跑任务**（失败运行头上的按钮；水位未推进即整批重走）：
    `POST /api/history/batches/{id}/redeliver` 那条整批重发端点已由 #147 删除。
  - 断言「链首必须是源动作才会记消息步」（本票外的那条已知缺口）在夹具构造时被再次实测到：纯 `HTTP_CALL` 打头的链
    跑完只有 `job_run`、一条消息步都没有。

**② 失败即停 + 重试退避**

- 入口：`ErrorHandling.configure`（`ErrorHandling`，#145 从 `RouteGenerator` 搬出）对全链
  `onException(Exception.class)`，`maximumRedeliveries=job.retryCount`、`redeliveryDelay=job.backoffMs`；
- `handled(handled)` —— MQ 消费主路由 `handled=true`（失败后不重投队列）；重放/轮询/断点/打包重发 `handled=false`
  （异常抛回调用方）；
- 最终失败进入 `StepLedger.recordFailure`（`StepLedger`）：`finishRun(FAILED)` + 若已生成消息则记一条 `FAILED` 消息步。

**③ 消息历史记录（成功/失败全程）**

- `MessageHistoryService`：`startRun`/`finishRun`（job_run）、`recordSuccess`/`recordFailure`（message_step，按
  `(run_id, message_id, step)` 幂等 upsert）、`redeliver`；`toJson` 处理 `StreamCache`/`InputStream`/`byte[]`。
- 统一回写（#88）：`finishRun` 结束运行后经 `JobLastRunWriter` 把该次运行的 status/error/finished_at 写回任务
  `last_run_status/last_run_at/last_error`（成功清空 `last_error`），覆盖 MQ 消费、自动调度、手动执行与断点重投；
  手动路径只**回读**任务返回，仅当触发层失败（未创建运行、失败 exchange 上没有 `edge.runId`）才兜底写
  FAILED + 根因。`last_error` 是「最近一次失败原因」，启用/重建失败自动停用时也由 `RouteLifecycle` 写入
  （#89，如 `sourceStep` 引用不一致），下一次成功运行清空。
- 路由内：`recordSuccessStep` 在每个动作片段成功尾部调用（`input`=进入该步数据，`data`=动作后数据，
  `businessKey`=`edge.businessKey`）；`READ_SQL` 为源动作，在 `split` 内首部 `beginMessage` 生成消息（不记消息步）。
- 数据形态：`dataSnapshot`/`inputSnapshot` 为 JSON 字符串；`status ∈ SUCCESS/FAILED/REDELIVERED`；
  `attempt` 是**该步的总尝试次数**（#109）：失败步 = 该步失败次数（末次也走异常回调），重试耗尽
  `retryCount=2` → `3`；重试一次后成功 → `2`；一次就成功 → `1`（哪怕更早的步骤重试过，也还是 `1`）。
  计数由 `ErrorHandling.configure` 的 `onExceptionOccurred`（`ErrorHandling`，实现在
  `StepLedger.noteAttemptFailure`）写在自己的 exchange property 上
  （`edge.failedAttempts`，与所属动作序号 `edge.failedAttemptsStep` 成对），不读 Camel 的
  `CamelRedeliveryCounter`——后者写在 message header 上，且 `handled=true` 的路由进失败处理器前
  `removeHeader`、`handled=false` 的路由先 `decrementRedeliveryCounter`，读它恒为 `null + 1`。

**④ 历史列表（分页/检索）**

- 入口：`HistoryController` → `MessageHistoryService.listRuns`/`listSteps`；
  `listSteps` 支持 `jobId`（先取该任务 runId 再 in）、`runId`、`messageId`、`businessKey`（like）、`status`；
- 关键类方法：MyBatis-Plus `selectPage`（需 `MybatisPlusConfig` 注册 `PaginationInnerInterceptor`），返回 `{total, records}`；
  数据形态：`Page<JobRun/MessageStep>` → `Map{total, records}`；过滤 `status`（前端默认 `FAILED`）、分页 `page/size`；
- 错误处理：`page`≥1、`size` 钳制 `[1,100]`。

**⑤ 断点重投（精确续跑）**

- 入口：`HistoryController.redeliver` → `MessageHistoryService.redeliver` → 投递 `direct:job-<id>-resume`，
  body = 该步 `inputSnapshot`、property `edge.resumeFromStep` = 该步序号；同时按 `(runId, messageId)` 查
  `step < resumeFrom` 且 `status = SUCCESS` 的消息步，把各自 `data_snapshot` 解析后放进 property
  `edge.resumeContext`（`Map<Integer step, Object data>`，#90）；
- 断点路由：`beginRun` + `beginMessage`（沿用 `edge.businessKey`）→ `appendChain(actions[1..])`，
  入口先把 `edge.resumeContext` 回填进 `context[step]`（`context[0]` 仍是本次重投的 body，语义不变），
  每个片段再判 `isResumeSkipped`（序号 < resumeFromStep 则跳过），从该动作按该步数据重放；
- 为什么必须回填：被跳过步骤不写 `context[index]`，而 FIELD_MAP 的**唯一输入是整份 context**（`fieldMapper.apply(context)`）
  ——规则 `sourceStep` 指向被跳过步骤时 `$s_N` 未定义，会**静默映射出空**（任务仍 SUCCESS）。上游步骤的输出并未丢失：
  它就在同一 `message_id` 的上游 `message_step.data_snapshot` 里；
- 边界：上游步骤无快照（源行、失败步、被跳步）→ 该步骤不进上下文（`edge.resumeContext` 照常投递，值为空 Map），
  行为与现状一致（下游引用仍是空，但不造成"部分可引用"的困惑）；`edge.resumeContext` 常驻投递（不做空值短路），
  断点路由对空 Map 是安全的无操作；
- **入口步骤是这条边界的硬缺口（2026-09-15 实测）**：`MQ_CONSUME`/重放入口的源步骤**从不写 `message_step`**，
  所以规则 `sourceStep=1` 的 MQ 链在重投时 `context[1]` 必缺 → 重投后的映射步**成功但 `data_snapshot = {}`**，
  直到下游写库才因空数据失败（实测 run 301/302：映射步 SUCCESS + `{}`，紧接着 upsert 报
  `Field 'order_no' doesn't have a default value`）。即 MQ 链的失败映射步"重投可用性"实质为零，见 `docs/design/known-gaps.md`；
- 错误处理：成功 → 原消息步 `status='REDELIVERED'`；失败 → 抛"重投失败：<原因>"且**不改**原步状态
  （#108 修复：`redeliver` 投递后检查返回 exchange 的 `getException()`/`EXCEPTION_CAUGHT`/`isFailed()`，
  失败即抛——`producer.request(uri, processor)` 这个重载**不重抛** exchange 上的异常，此前失败的重投
  照样返回成功、原步被标 `REDELIVERED`，而新 run 实为 `FAILED`）；
  任务未启用抛 `JOB_NOT_ENABLED`（此路正常）。

## 怎么验证

造数命令、验证查询与期望结果见 [`verify.md`](verify.md)「七条流程一览」；这条流程的不直观判据见该文 §2。
