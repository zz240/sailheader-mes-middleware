# API 契约

一句话：所有业务接口返回同一个信封，错误用稳定的字符串业务码，前端只认 `code`。

## 信封长什么样

| 情况 | 返回 | HTTP 状态 |
|---|---|---|
| 成功 | `{code:"OK", message:"ok", data:...}` | 200 / 201 |
| 失败 | `{code:"<业务码>", message:"...", data:null}` | 400 / 404 / 409 / 500 |

HTTP 状态保留语义，不一律 200。错误体还可以带一个 `field`，指到具体输入框。

## 业务码

集中在一个枚举里定义。**`code` 稳定不变，`message` 可以改文案。**

| 码 | 什么时候 |
|---|---|
| `OK` | 成功 |
| `PARAM_INVALID` | 入参不合法，通常带 `field` |
| `NOT_FOUND` | 目标不存在 |
| `CONFLICT` | 状态冲突 |
| `DUPLICATE_NAME` | 重名 |
| `JOB_NOT_ENABLED` | 任务没启用就执行 |
| `UNAUTHORIZED` | API Key 不对 |
| `INTERNAL_ERROR` | 兜底 |

粒度标准：**前端需要分支的场景**才单独给码，不需要分支的用大类。

## 有哪些端点

按控制器分组。「鉴权」一列：`—` = 控制台接口，现状没有账号体系；`X-API-Key` = 站点密钥（哈希落库、常量时间比较）。

| 分组 | 方法 | 路径 | 做什么 | 鉴权 |
|---|---|---|---|---|
| 任务 | GET / POST | `/api/jobs` | 列表 / 新建 | — |
| 任务 | GET / PUT / DELETE | `/api/jobs/{id}` | 详情 / 修改 / 删除（连带动作） | — |
| 任务 | PUT | `/api/jobs/{id}/status` | 启用 / 停用（重建路由） | — |
| 任务 | POST | `/api/jobs/{id}/execute` | 手动执行 / 重跑 | — |
| 任务 | POST | `/api/jobs/{id}/validate` | 校验配置（errors / warnings） | — |
| 动作 | GET / POST | `/api/jobs/{id}/actions` | 动作列表 / 加动作 | — |
| 动作 | GET / PUT / DELETE | `/api/actions/{id}` | 详情 / 修改 / 删除 | — |
| 数据源 | GET / POST | `/api/data-sources` | 列表 / 新建 | — |
| 数据源 | GET / PUT / DELETE | `/api/data-sources/{id}` | 详情 / 修改 / 删除 | — |
| 数据源 | POST | `/api/data-sources/{id}/test` | 连接测试 | — |
| 数据源 | POST | `/api/data-sources/{id}/probe` | 结构探测（读表结构） | — |
| 数据源 | GET | `/api/data-sources/{id}/suggest-table` | 建议表名（探测辅助） | — |
| 数据源 | POST | `/api/probe/sample` | 从一份样例 JSON 推字段清单 | — |
| 站点 | GET | `/api/sites`、`/api/sites/{id}` | 列表 / 详情 | — |
| 站点 | POST | `/api/sites/{id}/api-key` | 生成 / 轮换外部触发的 API Key | — |
| 字段映射 | GET | `/api/jobs/{jobId}/field-mapping-editor` | 编辑器上下文（规则 + 目标清单 + 样例） | — |
| 字段映射 | GET / POST | `/api/jobs/{jobId}/field-mapping-editor/source-fields` | 读某步字段清单 / 从粘贴 JSON 推 | — |
| 字段映射 | PUT | `/api/jobs/{jobId}/field-mapping-editor/samples` | 保存样例（204） | — |
| 字段映射 | POST | `/api/actions/{id}/probe-target` | 连库探测写目标字段 | — |
| 字段映射 | POST | `/api/field-mapping-editor/target-fields` | 从粘贴 JSON 推目标字段 | — |
| 字段映射 | POST | `/api/field-mapping-editor/validate` | 草稿只读校验 | — |
| 字段映射 | POST | `/api/field-mapping-editor/trial` | 试算（只读） | — |
| 历史 | GET | `/api/history`、`/api/history/steps` | 消息步检索（两条等价） | — |
| 历史 | GET | `/api/history/steps/{id}`、`/api/history/{id}` | 单步详情（两条等价） | — |
| 历史 | GET | `/api/history/runs`、`/api/history/runs/{id}` | 运行列表 / 详情 | — |
| 历史 | GET | `/api/history/runs/{id}/steps` | 一条运行的消息步索引 | — |
| 历史 | GET | `/api/history/runs/summary` | 计数条与每运行摘要 | — |
| 历史 | POST | `/api/history/steps/{id}/redeliver` | 断点重投（有合并的链会拒） | — |
| 外部触发 | POST | `/api/external/jobs/{id}/trigger` | 触发一次运行 | `X-API-Key` |
| 调试 | POST / GET | `/mock/mes/purchase-order`、`/mock/mes/received` | MES 替身：收报文 / 看收到的 | — |
| 调试 | POST | `/bom` | 打印一份请求体（联调用） | — |

分页只有消息历史在用（`page` / `size`），其余列表全量返回——见「限制与绕法」。

## 实现要点

- 业务异常统一走 `BusinessException(code, message, field)`；处理器只接它和 `Exception` 兜底，把 Spring 的默认错误格式挡住。
- 成功响应由 `ResponseBodyAdvice` 统一包信封；`/mock/**` 和 204 不包。
- 分页参数是 `page/size`，返回 `{total, records}`——目前只有消息历史在用。

## 限制与绕法

| 注意 | 会看到什么 | 怎么办 |
|---|---|---|
| 分页约定没推广 | 任务、数据源列表还是全量返回 | 数据量小，先接受 |
| `field` 只设计、没全用 | 前端高亮输入框只落了部分 | 新增接口时顺手带上 |

## 代码位置

| 区域 | 类 | 职责 |
|---|---|---|
| 成功包装 | `ApiEnvelopeAdvice` | 统一信封；排除 mock 与 204 |
| 异常兜底 | `ApiExceptionHandler` | BusinessException → 对应状态，其余 → INTERNAL_ERROR |
| 错误码 | `BusinessCode` | 字符串码的唯一定义处 |
| 前端解包 | `api/client.ts` | 解 `{code,message,data}`；`code!=OK` 抛 `ApiError` |

## 决策时间线

| 日期 | 事件 | 为什么 | 锚点 |
|---|---|---|---|
| 08-19 | 统一业务码信封 | 原格式三种混用；要对接 10+ 接口，需要稳定业务码 | DS-1 |
| 08-19 | 统一异常体系（BusinessException + 错误码注册表） | 54 处 throw、5 种异常语义混用 | DS-1 |
