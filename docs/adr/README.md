# 决策记录（ADR）

一份 ADR 记一个决策：当初为什么这么选、否掉了什么、代价是什么。
**正文冻结**——结论变了就新写一份，旧的那份只追加一行 `Amended by` / `Superseded by`。

先在这张表里找编号，再进正文。全仓引用一律写 `ADR-00NN`。

## 索引

| 编号 | 决策 | 状态 | 一句话 |
|---|---|---|---|
| [0001](0001-embedded-apache-camel.md) | 以 Apache Camel 作嵌入内核 | 生效 | 集成、重试、类型转换不自研，直接用 Camel |
| [0002](0002-northbound-southbound-transport.md) | 南北向非对称通信 | 生效 | 上行走出站 HTTP、下发走订阅 MQ；入口由链首动作种类决定，不设方向字段 |
| [0003](0003-failure-stop-retry-dead-letter.md) | 失败即停 + 重试退避 + 死信 | 生效 | 失败不推进水位，不承诺跨系统补偿，靠目标端幂等 |
| [0004](0004-mysql-for-config-store.md) | 统一用 MySQL 作配置库 | 生效 | 配置与运行记录都进 MySQL，不引入第二种存储 |
| [0005](0005-field-mapping-intelligence.md) | 字段映射智能化方向 | **部分失效** | 建议器链路已删（#152）；方向未否决，重启要新 ADR |
| [0006](0006-frontend-backend-split-single-image.md) | 代码前后端分离、交付单镜像 | 生效 | 开发分离，交付时前端 `dist` 打进 Spring Boot 镜像 |
| [0007](0007-data-source-connection-level.md) | 数据源连接级 | 生效 | 地址与鉴权在数据源，表 / 队列 / 路径在动作 |
| [0008](0008-read-write-dynamic-data-source.md) | 按动作动态路由数据源 | 生效 | 客户库与配置库可以分开，每个动作按自己的数据源走 |
| [0009](0009-message-history-and-reliability.md) | 从死信升级到消息历史 | 生效 | 运行 + 消息步两级记账，支持精确断点续跑；取代 0003 的死信表 |
| [0010](0010-mq-consume-exchange-binding.md) | MQ 消费绑定可配置 | 生效 | exchange 名/类型/绑定键归动作，不填按数据源名兜底 |
| [0011](0011-field-mapping-editor-rework.md) | 映射编辑器第一轮改版 | 生效 | 每个目标字段一行；校验收到后端一个只读接口 |
| [0012](0012-field-mapping-editor-round-two.md) | 映射编辑器第二轮 | 生效 | 片段转换、来源样例、试算与校验口径；修订 0011 的五条决策 |
| [0013](0013-console-visual-language.md) | 控制台统一视觉体系 | 生效 | 令牌层先行，分四期落地；第 4 期是 0016 |
| [0014](0014-sqlserver-data-source-and-sql-dialect.md) | SQL Server 数据源与方言收敛 | 生效 | 加 SQL Server 类型，分页/探测/只读校验的方言收到一处 |
| [0015](0015-http-call-response-on-chain.md) | HTTP 响应当动作输出上链 | 生效 | 响应进 `context[本动作序号]`，消息体还原为请求体 |
| [0016](0016-message-history-console.md) | 消息历史页对齐原型 | 生效 | 双栏控制台 + 只读聚合 + 单步计时；#129–#137 已落地 |
| [0017](0017-cardinality-change-and-message-history.md) | 基数变化原语与历史口径 | 生效 | 拆分 / 合并 / 还原三种形态；摘要行与整批重发已由 #147 作废 |

## 状态怎么读

- **生效**：按它做。正文里的结论可能被同份的 `Amended by` 行局部修正，那份以新行为准。
- **部分失效**：方向还在，某几条实现或结论已被后来的 ADR / 票据推翻。
- **已失效**：只作历史，不要再引用它的结论。

## 新增一份

文件名 `NNNN-kebab-case.md`，编号取下一个空号（当前到 0017）；标题写「决定了什么」，不写「关于 XX 的讨论」。
状态节写采纳日期、相关 ADR、以及它修订或取代了谁。写完在索引表加一行。

## 相关

- 术语：`GLOSSARY.md`
- 功能现状：`docs/features/`
- 每条流程跑到哪些类：`docs/flows/`
