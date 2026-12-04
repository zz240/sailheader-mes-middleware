# 文档地图

先在这张表里找到你要的那份，不要从目录树里翻。

## 三条路径

三条路径的第一站都是根 `README.md`——那是唯一一份讲「整体」的文档。

| 你是谁 | 按这个顺序读 | 读完能做什么 |
|---|---|---|
| 使用者（实施工程师） | 根 `README.md` → `user-guide.md` → `features/field-mapping/README.md` | 配通第一条链，并会配字段映射 |
| 运维 | `ops.md` → `flows/reliability-flow.md` → `agents/dev-environment.md` | 部署起来，判断一次失败该重跑还是该查对端 |
| 开发者 | 根 `README.md` 的「它分几层」→ 要动的功能页（`features/<功能>/`）→ 需要看代码时进 `flows/` 挑一条 | 先说清改动落在哪一层、会波及几处，再读代码 |

## 按你要做的事找

| 我要… | 看这份 | 内容 |
|---|---|---|
| 把网关跑起来、配通第一条链 | [user-guide.md](user-guide.md) | 操作手册：数据源 → 任务 → 动作 → 字段映射 |
| 部署、升级、现场排障 | [ops.md](ops.md) | 三个容器、Flyway 升级、排障四步、常见故障 |
| 半天内上手，走一遍真实任务 | [user-guide.md](user-guide.md) 的 §0–§7 | 从环境到触发的一条完整路径 |
| 改某个功能，先搞清现状 | [features/README.md](features/README.md) | 每个功能一页：怎么用 + 现状 + 时间线 |
| 看系统有哪些功能、谁在用 | [../README.md](../README.md)「谁在用、能做什么」 | 用例图与角色表 |
| 查一个词是什么意思 | [../GLOSSARY.md](../GLOSSARY.md) | 跨模块的领域词，含每个词的禁用说法 |
| 查表结构与表之间怎么关联 | [design/data-model.md](design/data-model.md) | ER 图 + 每张表存什么 |
| 查容量、并发、安全这些约束 | [design/quality-attributes.md](design/quality-attributes.md) | 质量属性表：现状、保证、后果 |
| 顺着一条数据流读代码 | [flows/README.md](flows/README.md) | 七条流程跑到哪些类，每份三段：是什么 / 逐环节 / 怎么验证 |
| 造一条数据、判断跑没跑对 | [flows/verify.md](flows/verify.md) | 七条流程的造数命令、验证查询与期望结果 |
| 判断一个需求能不能接、一个现象是不是已知问题 | [design/known-gaps.md](design/known-gaps.md) | 今天做不到的、已知会出错的、待定问题，一条一句带证据 |
| 知道当初为什么这么设计 | [adr/README.md](adr/README.md) | 17 份决策的索引：编号、状态、一句话；正文冻结 |
| 配对接场景、写实施规格 | [design/docking-scenarios-spec.md](design/docking-scenarios-spec.md) | 公共约束 + 七条场景：背景与业务时序、规格、验收 |
| 对着原型还原视觉 | [design/DESIGN-HANDOFF.md](design/DESIGN-HANDOFF.md) | 字段映射画布的视觉契约；ADR-0013 / ADR-0016 把它当依据引用 |
| 查候选对接场景（已挑选，存档） | [design/real-docking-cases.md](design/real-docking-cases.md) | 25 条候选与挑选建议；挑中的已写成 spec |
| 跑真机脚本、页面级验收 | [../tools/shadow-site/README.md](../tools/shadow-site/README.md) · [../tools/ui/README.md](../tools/ui/README.md) | 影子站点与 Playwright 脚本怎么跑、造数脚本在哪 |
| 跑测试、装钩子、环境出问题 | [../README.md](../README.md)「快速运行」 + [agents/dev-environment.md](agents/dev-environment.md) | 命令在 README；本机坑在 agents |
| 写测试、做评审 | [agents/testing.md](agents/testing.md) 与 [../CODING_STANDARDS.md](../CODING_STANDARDS.md) | 测试规约与代码规范 |
| 写或改一份文档 | [agents/doc-maintenance.md](agents/doc-maintenance.md) | 改完五步、怎么写、写完自查 |
| 让 agent 在这个仓库干活 | [../AGENTS.md](../AGENTS.md) | 入口、token 预算、交付流程 |
| 查外部事实（Camel / MQ 声明行为） | [research/camel-spring-rabbitmq-declaration-facts.md](research/camel-spring-rabbitmq-declaration-facts.md) | camel 4.10.2 源码核对过的事实，ADR-0010 的依据 |
| 查映射引擎选型依据 | [research/mapping-framework.md](research/mapping-framework.md) | JSONata / JOLT / AtlasMap 对比，ADR-0005 的依据 |
| 查一次性评估（当时证据，别当现状） | [research/README.md](research/README.md) | 五份调研各自回答什么、还能不能当依据 |

## 每类文档负责什么

| 位置 | 维护状态 | 回答什么 | 不写什么 |
|---|---|---|---|
| 根 `README.md`「它为什么长这样」 | 活 | 系统为什么长这样 | 类名、操作步骤 |
| 本页 | 活 | 我要做的事在哪 | 内容本身 |
| `GLOSSARY.md` | 活 | 这个词是什么 | 怎么用 |
| `user-guide.md` | 活 | 照着点哪里能配通 | 设计取舍 |
| `features/<功能>/README.md` | 活 | 怎么用 + 现在是什么 | 时序图（属于 flows） |
| `flows/<流程>.md` | 活 | 这条流程跑到哪些类 | 造数命令（属于 `verify.md`）、缺口（属于 `known-gaps.md`） |
| `flows/verify.md` | 活 | 怎么造数、在哪看、看到什么算对 | 代码在哪（属于各流程页） |
| `adr/` | 冻结 | 当初为什么这么选 | 现状（会过期） |
| `adr/README.md` | 活 | 哪份 ADR 还作数、编号是哪一份 | 决策正文本身（在各自的 00NN 文件里） |
| `design/` | 活 | 设计稿、对接场景规格、数据模型、质量属性 | 已落地的现状（属于功能页） |
| `design/known-gaps.md` | 活 | 今天做不到什么、已知会出错什么 | 已修好的（修好就删行） |
| `diagrams/` | 活 | 图的源文件与渲染产物（用例、数据模型） | 说明文字（写在引用它的页里） |
| `research/` | 只读 | 外部事实、选型与实测 | 项目自身的设计结论（属于 ADR） |
| `agents/` | 活 | 人和 AI 怎么在这仓库干活 | 业务 |

**只允许一份承担「整体」**：根 `README.md` 那一节。功能页不写「系统全貌」。

## 约定

1. 冻结文档 `adr/` 只追加状态与 `Amended by` / `Superseded by` 链接，不改正文。
2. **代码引用默认写符号，不写行号**：Java 写 `类名#方法名`（方法不确定就只写类名），前端写模块名（如 `useMappingDraft.ts`）。符号在仓库里必须唯一，不唯一的补一层目录。
3. **行号只留给入口**：每个流程最多两处，写成 `全路径:行号` 并在后面标「（入口）」。其余一律用符号。判据：要跳过去看一眼的用行号，要读一遍理解的用类名。
4. 提到另一份文档时给相对链接，不要只说「见走查文档」。索引靠链接，不靠记忆。
5. 新增位置：功能现状 → `features/<功能>/README.md`；代码走查 → `flows/<流程>.md`；决策 → `adr/NNNN-*.md`；给 agent 的规程 → `agents/`；只在一个功能里用的词 → 该功能页的「术语细节」，**不进 `GLOSSARY.md`**。
6. 引用 ADR 一律写 `ADR-00NN`（四位数字 + `ADR-` 前缀）。不要写 `adr/00NN`，也不要写裸 `0000`，两种写法脚本都查不到。
7. 每条 ADR 至少要被一个 `features/*/README.md` 引用；没人引用的就是孤儿 ADR，`tools/check-docs.ps1`（#149）会报。
8. **features 与 flows 不重复**：features 回答「怎么配、为什么这样」，不放代码引用；flows 回答「跑到哪些类」，不重复定义概念，也不重抄造数命令（造数在 `flows/verify.md`）。同一句话要跟着代码变就放 flows，跟着功能行为变就放 features；两边都得跟着变，就改成一句指针。
9. **数字只写一处**：上限、超时、重试默认值只写在 [`design/quality-attributes.md`](design/quality-attributes.md)；别处要用就给指针。复制一份数值就是多一处将来要同步的地方。
10. 怎么写、改完走哪五步、写完自查：见 [`agents/doc-maintenance.md`](agents/doc-maintenance.md)。

## 已知文档债

不记数字——数字一改就假。只记还在的事。

| 问题 | 现在的情况 | 处理 |
|---|---|---|
| 代码引用会随代码漂移 | 主要存量在 `docs/flows/field-mapping/` 四份形态页（`文件:行号`） | 新写的一律用类名或模块名、行号只留入口；旧的改到哪份顺手改哪份，不批量返工 |
| 检查只覆盖形式，不覆盖内容 | `tools/check-docs.ps1` 查死链、孤儿、ADR 编号与索引；查不出「这份内容已经过期」 | 内容是否过期只能靠读到的人判断：改代码时顺手核对，对不上就改 |
| flows 走查落后代码 | 七条主流程已于 2026-12 按当前代码重核；字段映射四份停在 10~11 月 | 不批量返工；读到哪份发现对不上就顺手改 |
