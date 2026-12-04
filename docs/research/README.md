# 调研与实测

这些是**证据**，不是现状。每份都写清「当时为了回答什么问题」，结论如果已经进了 ADR 或质量属性表，就以那边为准。

| 文件 | 回答什么问题 | 还能不能当依据 |
|---|---|---|
| [camel-spring-rabbitmq-declaration-facts.md](camel-spring-rabbitmq-declaration-facts.md) | Camel 4.10 的 RabbitMQ 声明行为到底是什么 | **能**，按 tag 读源码核对的；ADR-0010 的依据 |
| [mapping-framework.md](mapping-framework.md) | 映射引擎选 JSONata 而不是 JOLT / AtlasMap / 自研，凭什么 | **能**，是 ADR-0005 与 ADR-0013 的依据；里面的行号会漂 |
| [token-budget.md](token-budget.md) | 为什么每步重读整段上下文会让成本按平方涨 | **能**，`AGENTS.md` 的 token 预算一节引它 |
| [ui-visual-refresh-scope.md](ui-visual-refresh-scope.md) | 把控制台换成原型那套视觉，工作量有多大 | **只作当时证据**：数字只对 2026-11-18 那个提交成立，结论已进 ADR-0013 |
| [ai-collaboration-landscape.md](ai-collaboration-landscape.md) | 业界治「文档散 / 规划失控 / 能力边界不清」有哪些做法 | **只作选型菜单**：本项目采纳了什么写在 `AGENTS.md`，不在这里 |

新增一份时：文件名用 kebab-case，开头两句写清「调研时间 + 要回答的问题 + 结论用在哪」，过期了就在上表改「还能不能当依据」那一列。
