# 配置流（数据源 / 任务 / 动作 / 站点）

## 这条流程是什么

入口 = 前端四个页面 + REST（`DataSourceService` / `JobService` / `ActionService`）；落点 = 配置库的 `data_source` / `job` / `job_action`，启用时再编译成 Camel 路由。
功能页见 [`features/config-ui`](../features/config-ui/README.md)；这是配置期流程，没有对应的业务场景。

## 流程详解

### 时序图

```mermaid
sequenceDiagram
    participant UI as 前端(数据源/任务页)
    participant API as Controller
    participant SVC as DataSource/Job/ActionService
    participant CFG as 类型化配置(sealed)
    participant DB as MySQL(配置表)
    participant VLD as JobValidationService
    participant REG as RouteRegistry/CamelContext

    UI->>API: POST /api/data-sources
    API->>SVC: DataSourceService.create()
    SVC->>CFG: DataSourceConfig.from(type,addition).validate()
    CFG-->>SVC: 通过/抛400
    SVC->>DB: insert data_source
    UI->>API: POST /api/jobs + /api/jobs/{id}/actions
    API->>SVC: JobService.create / ActionService.add
    SVC->>CFG: ActionConfig.from(kind,addition).validate() + 链约束
    SVC->>DB: insert job / job_action
    UI->>API: POST /api/jobs/{id}/validate
    API->>VLD: JobValidationService.validate()
    VLD->>DB: ConnectionTester / ReadOnlySqlValidator / StructureProbe
    VLD-->>UI: { valid, errors, warnings }
    UI->>API: PUT /api/jobs/{id}/status {status:1}
    API->>REG: RouteRegistry.enable()
    REG->>SVC: RouteGenerator.build()(编译片段)
    REG->>DB: 注册路由到 CamelContext.addRoutes()
```

### 逐环节代码走查

| 环节 | 业务动作 | 入口（类 / 方法） | 关键类方法 | 数据形态变化 | 错误处理 |
|---|---|---|---|---|---|
| 建数据源 | 录入连接实例 | `DataSourceService.create` | `DataSourceRequest` `@JsonCreator` 按 `type` 分派 → `DataSourceConfig.from().validate()` | JSON → 类型化 record → `toMap()` 落库 | 未知键/缺必填→400；同站点重名→409（`DUPLICATE_NAME`） |
| 建任务 | 录入任务元信息 | `JobService.create` | `JobService.validate` | JSON → `Job` 实体 | 必填/重名→400/409 |
| 建/改动作 | 按类型填字段 | `ActionService.add` / `update` | `ActionConfig.from().validate()` + `validateChain` | `Action` + `addition`（JSON 列） | MQ_CONSUME 只能链首、序号唯一、最多一个 CONSUME/水位 READ_SQL |
| 配置校验 | 连通性+只读 SQL+北向字段存在性 | `JobValidationService.validate` | `validateRemoteAction`、`validateSql` | 无状态变更 | errors 阻断启用，warnings 仅提示 |
| 启用 | 注册/移除路由 | `RouteRegistry.enable` / `disable` | `RouteGenerator.build` | 配置 → Camel `RouteBuilder` | 注册失败→停用任务；启动 `reloadEnabledJobs` 单个失败跳过 |

配置强类型分派：`DataSourceRequest`/`ActionRequest` 用 `@JsonCreator` 手工分派（Jackson `EXTERNAL_PROPERTY` 对
record 不可用），`DataSourceConfig.from` / `ActionConfig.from` 用 `rejectUnknownKeys` 拒绝未知键（DS-2）。

## 怎么验证

造数命令、验证查询与期望结果见 [`verify.md`](verify.md)「七条流程一览」；这条流程的不直观判据见该文 §2。
