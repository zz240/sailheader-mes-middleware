# 字段映射（走查总览）：规则模型 → 编译 → 求值，两档校验与保存那道门

> 本轮走查（2026-09-16，第三次；#117 编辑器拆份之后）**只读当前工作树代码，未运行任何测试或真机脚本**。
> 文中「文件+行号」取自本轮读到的版本；凡引用历史实测，均注明当时的验收脚本或测试类。
> 术语用 `GLOSSARY.md` 的定义；决策依据见 `docs/adr/0011`、`docs/adr/0012`；功能现状见 `docs/features/field-mapping/README.md`。

## 这个目录讲什么

字段映射 = **FIELD_MAP 动作**：把链上更早某一步的输出，按规则转换成后续动作要消费的目标结构。
入口只有一个——动作表上的「编辑映射」；落点 = 一个目标对象（`Map`），交给后面的 `HTTP_CALL` / `MQ_PUBLISH` / `WRITE_UPSERT`。

按映射形态拆成四份，本文件只讲形态无关的三件事：编辑器怎么装配、校验与保存那道门怎么设、规则怎么变成表达式并在消息到达时求值。

| 形态 | 规则形状 | 产物文件 |
|---|---|---|
| 标量行 | 一个目标字段一行 → 行级转换（STRING/INT/DATE/ENUM/CONSTANT/INDEX） | [scalar-row-mapping.md](scalar-row-mapping.md) |
| 数组 / 层级 | 数组行选来源数组 + 子行相对路径 + 「外层」引用 → 目标数组 | [array-mapping.md](array-mapping.md) |
| 拼接 / 片段 | 一个目标字段多段拼起来，每段各挂一个转换 | [concat-part-mapping.md](concat-part-mapping.md) |
| 手写表达式 | `mode=EXPRESSION`：整段 JSONata，跳过规则树校验 | [expression-mode.md](expression-mode.md) |

## 流程详解

### 时序图（形态无关的主链）

```mermaid
sequenceDiagram
    participant U as 实施工程师
    participant VIEW as JobsView
    participant WB as FieldMappingWorkbench（装配层）
    participant DRAFT as useMappingDraft
    participant EC as FieldMappingEditorController
    participant ES as FieldMappingEditorService
    participant DVS as MappingDraftValidationService
    participant AS as ActionService
    participant FMC as FieldMappingConfig
    participant RG as RouteGenerator
    participant MAP as JsonataFieldMapper

    U->>VIEW: 点「编辑映射」
    VIEW->>WB: 打开抽屉
    WB->>EC: GET /api/jobs/{id}/field-mapping-editor
    EC->>ES: context(jobId, actionId, actionIndex)
    ES-->>WB: 规则 / 目标清单 / 来源样例（latestOutput :164）
    U->>DRAFT: 点「校验配置」
    DRAFT->>EC: POST /api/field-mapping-editor/validate
    EC->>DVS: validate(request)
    DVS->>FMC: problems()（结构错 + 编译期错）
    DVS->>DVS: chainProblems / sampleWarnings / missingSourceStepHints
    DVS-->>WB: errors[] / warnings[] / compiled{jsonata,rulesJson}
    U->>DRAFT: 点「保存」
    DRAFT->>AS: POST|PUT /api/jobs/{id}/actions
    AS->>FMC: validate() → problems()
    Note over RG: 启用 / 重建路由时
    RG->>FMC: 取 rules 或 expression（:278-283）
    RG->>MAP: JsonataFieldMapper(rules) / fromExpression(expr)
    Note over MAP: 消息到达时 apply(context)
```

### 逐环节代码走查（形态无关）

| 环节 | 业务动作 | 入口（文件+行号） | 关键类方法 | 数据形态变化 | 错误处理 |
|---|---|---|---|---|---|
| 编辑器装配 | 抽屉 + 状态编排 + 键盘 | `frontend/src/views/JobsView.vue:117`、`:245`；`components/FieldMappingWorkbench.vue:370`（接线）、`:152-158`（子组件与组合式函数） | `useWorkbenchState` / `useMappingDraft` / `keyIntent` | 动作 `addition` → 行模型 | 子组件不发请求（#98 D1 的延续） |
| 拉上下文 | 打开编辑器时那份事实 | `web/FieldMappingEditorController.java:39-40`；来源清单 `:47` → `service/FieldMappingEditorService.java:61`、`latestOutput:164` | `context` | 动作链 + 最近一次成功运行输出 → 编辑器视图 | 探不到结构 → 空清单（**不是**配置的错） |
| 校验草稿 | 「校验配置」 | `web/FieldMappingEditorController.java:69-70` → `service/MappingDraftValidationService.java:60`（模式分岔 `:213`、编译 `:176`、规则 JSON `:197`） | `validate` | 草稿 + 目标清单 + 样例 → `errors[]/warnings[]/compiled` | 只读：不写库、不改规则格式 |
| 结构错 | 后端会不会拒 | `config/action/FieldMappingConfig.java:68`（`validate()` 抛 `problems()` 拼成的一条）、`:86` | `problems()` | 规则树 → 问题列表 | #113 补重复目标/前缀冲突、#114 补目标字段路径不合法 |
| 链一致性 | sourceStep 指得对不对 | `service/ChainConsistencyValidator.java:42`、`:82`（草稿校验共用）、`:105`；`service/JobValidationService.java:142` | `check` / `checkRules` / `describeAll` | 动作链 + rules → 问题列表 | sourceStep 悬空/错位/指向自己或更晚 → 错误 |
| 保存 | 写库那道门 | `service/ActionService.java:120`（`validate` 定义）；新增 `:55` `validate` / `:56` `addition().validate()` / `:57` `validateChain`，修改 `:71` / `:72` / `:73`；存完 `rebuildRoutesIfEnabled`（`:65` / `:81`） | — | 编辑器草稿 → `addition` JSON | 有问题 → 400，消息是**全部**结构问题用 `；` 连接 |
| 编译 | 路由构建期一次 | `service/ActionFragment.java:58-60`（FIELD_MAP 那段片段）→ `mapping/JsonataRuleCompiler.java:36`、`mapping/JsonataFieldMapper.java:26`（`fromExpression`） | `compile` | `rules` / `expression` → JSONata 表达式 | 编译期错已在 `problems()` 里报，构建期不再第一次遇见 |
| 求值 | 消息到达那一步 | `mapping/JsonataFieldMapper.java:46`（引擎 dashjoin jsonata 0.9.10，`spike/pom.xml:119`；实例在构建期建好、跨消息复用，`service/ActionFragment.java:58-61`） | `apply` | 上下文 `Map<Integer,Object>` → 目标对象 | 求值异常 → FAILED 消息步 |
| 输入规范化 | 求值前处理 JDBC 值 | `mapping/JsonataInputs.java:22` | `normalize` | 非 JSON 安全的 JDBC 类型 → JSON 值 | — |

### 两档校验与保存那道门（各形态的具体检查见各份文件）

- **错误** = 这份草稿现在存下去后端会拒，只有两类：**结构错**（`FieldMappingConfig.problems()`，
  `config/action/FieldMappingConfig.java:87`，`validate():67` 抛的就是它拼起来的那一条）与**链问题**
  （`ChainConsistencyValidator`）。#113 起编译期才发现的重复目标字段 / 前缀冲突也在这里报，#114 起目标字段路径
  不合法（`a..b` / `.a` / `.`）同样在这里报——以前它们只在启用重建路由时才暴露。
- **警告** = 能存能跑、结果大概不是你要的：依赖目标清单与来源样例的六条（`service/MappingSampleChecks.java`
  `unknownSources:69` / `missingRequiredTargets:91` / `uncoveredEnumValues:104` / `textIntoNumberTarget:117` /
  `emptyConcatParts:138` / `datePatternWarnings:160`）+ 顶层漏写 `sourceStep` 的提示
  （`MappingDraftValidationService.missingSourceStepHints:154`）。后端从来不拒这几种。
- **保存只被错误拦住**（`frontend/src/mapping/useMappingDraft.ts:227` 保存、`:76` 校验、`:161` `hasValidation`）：
  行右侧那三种状态**只由后端那一次结果给**；没校验过的草稿不冒充校验过。
- **日期格式串两层**：合法性是**错误**（`mapping/DatePatterns.java:44` `isLegal` / `:49` `problem`，默认值 `:35`），
  按样例值真跑一遍跑不出来是**警告**（`mapping/JsonataFunctions.java:57` `canFormat`，运行时实现是 `:43` `formatDate`）。
- **请求与响应形状**：`web/dto/MappingDraftRequest.java:24-31`（`draft` / `targets` / `sourceFields` /
  `sourceFieldsStep` / `earlierActionIndexes` / `defaultSourceStep` / `actionIndex`）、
  `web/dto/MappingDraftValidation.java:20-24`（`valid` / `errors[]` / `warnings[]` / `compiled{jsonata,rulesJson}`）；
  问题定位用 `Problem(target, parent, message)`（`:33`，数组子行写相对路径）。
- **它替代不了 `POST /api/jobs/{id}/validate`**：那个按 job id 校验**已经存进数据库**的配置
  （`web/JobController.java:115-116`）。

## 测试环境

| 要什么 | 用在哪 | 本轮是否启动 |
|---|---|---|
| 后端 8080 | 编辑器上下文、`/api/field-mapping-editor/validate`、`/api/jobs/{id}/validate`、`/api/mapping-suggestions` | 未启动（本轮只读代码） |
| 配置库 MySQL | 动作、规则、消息步（来源样例取自最近一次成功运行） | 未启动 |
| 浏览器 + `tools/ui/*.cjs` | 真机 UI 验收（脚本自带 playwright，按功能命名） | 未运行 |
| 什么都不用 | 编译与求值（`mapping/JsonataRuleCompilerTest`、`JsonataS0SpikeTest`）、纯前端模块自检 | 未运行 |

前端 `frontend/src/mapping/` 里除 `useWorkbenchState.ts`、`useMappingDraft.ts` 两个组合式函数外都是纯模块
（不碰 DOM、不发请求），可以用 `node --experimental-strip-types` 直接跑。

## 测试数据与造数指导

形态无关的三份最小输入（各形态的细则见各份文件）：

| 要给什么 | 形状 | 用在哪 |
|---|---|---|
| 规则草稿 | `{"rules":[{"sourceStep":1,"source":"order_no","target":"sheet_no"}]}` | 保存 / 校验 / 编译 |
| 手写表达式草稿 | `{"mode":"EXPRESSION","expression":"{ \"sheet_no\": $s_1.order_no }","rules":[]}` | 同上（`mode` 分岔） |
| 校验请求 | `{"draft":{...},"targets":[{"path":"sheet_no","type":"VARCHAR","required":true,"element":null}],"sourceFields":[{"path":"order_no","type":"VARCHAR","samples":["PO-2026-001"]}],"sourceFieldsStep":1,"earlierActionIndexes":[1],"defaultSourceStep":1,"actionIndex":2}` | `POST /api/field-mapping-editor/validate` |

**失败样例（形态无关的那两条）**：

| 失败 | 入 | 出 | 验证 |
|---|---|---|---|
| 两条规则写同一个目标字段 | 两条 `target` 都写 `sheet_no` | 400 | 消息含「重复映射」，且 `errors[]` 里也有一条（#113） |
| 顶层规则 `sourceStep` 指向自己 / 更晚 / 不存在的动作 | `sourceStep: 3`（本动作序号 2） | 400 | `ChainConsistencyValidator.describeAll` 的原话（#89） |

## 验证操作

```powershell
# 只读校验编辑器里的草稿（不写库）
curl -X POST http://localhost:8080/api/field-mapping-editor/validate -H "Content-Type: application/json" -d '{...}'
# 校验已经存进库的配置
curl -X POST http://localhost:8080/api/jobs/1/validate
# 相关测试（本轮一条都没跑）
mvn -f spike/pom.xml test -Dtest='JsonataRuleCompilerTest,MappingDraftValidationServiceTest,FieldMappingEditorControllerTest,JobValidationServiceTest'
node --experimental-strip-types frontend/src/mapping/checks.ts
```

## 实测结论

> 本表只收**跨形态**的条目；五份形态文件各自还有自己的「实测结论」。各文件里的 `N*` 是**该文件内**的新发现
> 编号，跨文件不连续（判据：走查只产出文档与建议清单，路由方式见 [../README.md](../README.md) 文末）。

| 现象 | 建议 | 理由 | 类型 | 涉及功能 | 状态 |
|---|---|---|---|---|---|
| N4 `AGENTS.md` 的 token 预算一节写「最大文件 `frontend/src/mapping/checks.ts`（1610 行）、`MappingDraftValidationServiceTest`（1272 行）」「`MappingRowList.vue`（约 755 行）」——这三份在 #113/#114/#117 之后都长了；本轮按**整文件行数（含空行）**数是 **1706 / 1309 / 775** | 下次动 `AGENTS.md` 时把三个数更新，并注明口径「含空行的整文件行数」：`Get-Content <f> \| Measure-Object -Line` 会**漏掉空行**，同一份文件它数出 1547 / 1118 / 696——口径不写清就会越改越乱 | 预算一节是用来决定「先读哪一份」的，数字错了选文件就错 | 文档偏差 | 字段映射 | 待评估 |
