# AI 协作落地：市面上的做法清单

调研时间 2026-11-14。目的：回答「文档不内聚、规划失控、能力边界不清」三类问题，业界有哪些现成做法、各自成本与证据。

**这是一份选型菜单，不是本项目的决定。** 项目自己采纳了什么写在 `AGENTS.md` 与 `docs/` 的规则里；每条做法展开的论证已删，只留下结论与出处。

## 一、按成本排的做法

| 做法 | 治什么 | 成本 | 出处 |
|---|---|---|---|
| Diátaxis 四分类（教程 / 操作 / 参考 / 解释） | 文档散、读不出整体 | 极低，只改目录 | <https://diataxis.fr/start-here/> |
| C4 四层缩放 + 一张图一件事 | 每次只讲一个点 | 低 | <https://c4model.com/> |
| ADR（决策记录） | 决策丢失、在冗余上加意见 | 低，一页一次 | <https://www.jfokus.se/jfokus25-preso/Architecture-Decision-Records.pdf> |
| Plan mode（工具内置的先规划后动手） | 不问就动手 | 零 | — |
| `AGENTS.md` / `CLAUDE.md` 仓库约定 | 每次重讲项目规矩 | 低 | <https://code.claude.com/docs/en/best-practices> |
| 增强编码（Kent Beck） | 没有掌控感 | 中，要自律 | <https://kentbeck.com/summaries/augmented-coding-beyond-the-vibes/> |
| SDD 规格驱动（Spec Kit / Kiro 等） | 扩展没思路 | 高，且业界自己没跑通 | <https://martinfowler.com/articles/exploring-gen-ai/sdd-3-tools.html> · <https://www.thoughtworks.com/zh-cn/radar/techniques/spec-driven-development> |
| AI-DLC（AWS） | 人机分界 | 很高，组织级 | <https://builder.aws.com/content/3KjWpM4sqd5f0zjUtE67OfUa7rk/ai-driven-development-life-cycle-ai-dlc-on-aws-a-new-approach-to-software-engineering> |
| Tessl（spec-as-source） | 规格即源码 | 很高，激进范式 | <https://github.com/qte77/ai-agents-research/blob/main/docs/non-cc/frameworks/spec-driven-frameworks-landscape.md> |

## 二、能力边界的证据（这几条最值钱）

| 结论 | 证据 |
|---|---|
| 自我感觉不可信：开发者以为快了 20%，实测慢了 19% | METR 随机对照实验 <https://ar5iv.labs.arxiv.org/html/2510.21413> · <https://arstechnica.com/ai/2025/07/study-finds-ai-tools-made-open-source-software-developers-19-percent-slower/> |
| 同样的工具，问概念的人学会了、要代码的人没学会 | Anthropic 随机对照实验 <https://dl.acm.org/doi/full/10.1145/3706598.3713778> · <https://www.infoq.com/news/2026/02/ai-coding-skill-formation/> |
| 理解债：AI 生成的代码读不懂，成本在几个月后才显形 | <https://www.oreilly.com/radar/comprehension-debt-the-hidden-cost-of-ai-generated-code/> |
| 用 AI 产出越多，自己越少动脑 | MIT <https://www.media.mit.edu/publications/your-brain-on-chatgpt/> |
| AI 是放大器，不是解药 | DORA 2025 <https://cloud.google.com/blog/products/ai-machine-learning/announcing-the-2025-dora-report> |
| 约束层（harness）比提示词更能决定产出 | <https://gitee.com/yawpei/harness-engineering-orange-book> |

## 三、当时的三条判断（仍适用）

1. **治「解释」的方案便宜，因为它们只规定结构、不增加流程。** 不需要新方法论，只需要给现有文档一个固定的分类和固定的层级。
2. **治「规划」的方案贵，而且业界自己没跑通。** Thoughtworks 对 SDD 的原话是「繁琐且主观」。
3. **没有一条方案能替代「自己做决定」。** 所有方案都在安排谁来审、审什么，没有一条能把判断力外包出去。
