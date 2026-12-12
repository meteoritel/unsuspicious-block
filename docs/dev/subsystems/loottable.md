# 战利品表系统

> `core/loottable/` 包的架构：战利品表的解析收录、平台注入、物品稳定签名与概率模拟估算。
> 本文件是战利品表子系统的技术路线入口。解析细则、签名机制、场景规划与缓存设计见[战利品表机制细节](../internals/loottable-mechanics.md)；函数规则与概率展示见[战利品表函数与展示规则](../internals/loottable-functions-and-display.md)；目录整代构建与玩家进度见[考古笔记系统](journal.md)。

## 1. 代码地图

| 层 | 位置 |
|---|---|
| 资源快照 | `LootTableSourceSnapshot`（生效注册表、目录语义、可达引用与内容摘要） |
| 引用图 | `core/loottable/graph/`：`LootTableReferenceGraph`（直接子表、可达集、子树与强连通环）、`LootCallSite`（调用位置和类型）、`RuntimeLootLinks`（平台注入门槛和钓鱼上下文） |
| 编译 | `core/loottable/analysis/`：`LootTableCompiler`、`CompiledLootTable`、`LuckSpec`、`LuckGateAnalysis`、`LuckGate`、`LootConditionHandler(s)`、`LootConditionInfo`、`ConditionSemantics`、`LootFunctionHandler(s)`、`LootFunctionInfo`、`LootFunctionDescriptions`、`LootFunctionDescribeSupport`、`LootParseUtil` |
| 读模型与查询 | `core/loottable/catalog/`：`LootTableCatalog`（跨模块共享记录类型）、`NormalizedRulePool`（代次级共享条件/函数池）、`CatalogIndexData`、`TableDetailData`、`ScenarioMeasurementDelta`、`LootOriginKind`、`Probability`、`DeclaredChance`、`LootTableProjector`、`StaticTableProjection`、`ItemDefinitionAccumulator`、`CatalogQueryIndex`、`LootTablePattern`、`LootTableNames`、`LootTableTranslationStore`、`MissingTranslationKeyExporter` |
| 签名 | `core/loottable/signature/`：`LootResultSignature`、`LootResultMatcher`、`LootResultPreviewCache`、`LootCounts`、`LootSignaturePolicy` |
| 概率 | `LootRuleSet` 收集有序平台规则与配置，`LootProgramCompiler` 编译实际调用与场景，`LootProgramEvaluator` 计算经过原生函数与有序列表操作的联合观测，`LootProgramSampler` 执行受限抽样，`LootProbabilitySimulationWorker` 排队及发布。 |
| 注入 | `core/loottable/injection/`：`ArchaeologyLootInjector`、`ArchaeologyLootInjectors` |
| 自定义条件 | `core/loottable/condition/`：`ModLootConditions`、`ToolEnchantmentCondition` |
| 诊断 | `core/loottable/diagnostics/`：`LootDebugMode`（调试表收录）、`LootModifierDiagnostics`、`LootModifierRuntimeProfiler`（按需只读运行画像）、`LootModifierDraftExporter`（待审校草案导出）；`/usb journal catalog glm` 提供画像、槽位巡检与草案导出 |
| 上层组装 | `core/journal/catalog/`：`ArchaeologyJournalCatalog`、`LootTableAnalysisSession`、`CatalogGeneration` |
| 声明注入展开 | `core/loottable/injection/DeclaredInjectionExpansion` 按宿主链接注入物品和子表，并保留原有路径归属。 |
| 数据资源 | `data/unsuspiciousblock/loot_table/`；补充表名位于 `config/unsuspiciousblock/loot_table_lang/<language>.json` |
| 网络 | `CatalogIndexData`、`TableDetailData`、`Descriptor` 与 `ScenarioMeasurementDelta` 经 `CatalogStreamCodec` / `CatalogRuleCodec` / `JournalTargetCodec` / `JournalTextCodec` 紧凑编解码（见[网络与同步](../foundation/network.md)） |
| Mixin | `NestedLootTableMixin` 记录原生嵌套表来源，`SimulationCompositeConditionMixin` 读取组合条件子项；NeoForge 平台经访问器读取活跃 GLM 与外层条件，并以 `CommonHooksLootModifierTrackingMixin`、`LootTableModifierTrackingMixin` 协同捕获 GLM 调度与子表调用 |
| 平台差异 | 注入器：Fabric 显式调用 `maybeReplace`，NeoForge 空实现（由 GLM 在 `getRandomItems` 内完成）；重载监听：`ResourceManagerHelper` vs `AddReloadListenerEvent` |

## 2. 核心数据流

### 2.1 静态目录四层管线

每个资源代次共用生效表及有序修改器。目录用同一批生效表构建引用图、解析获取路径和准备概率输入。`DeclaredInjectionExpansion` 从已识别的平台规则展开物品与子表注入。

```mermaid
flowchart LR
    RM["生效资源 + 注册表 ID"] --> Snap["LootTableSourceSnapshot"]
    Snap --> Graph["LootTableReferenceGraph (闭包 / SCC / 边类型)"]
    Snap --> Comp["CompiledLootTable (上下文无关单表编译)"]
    Graph --> Proj["LootTableProjector (+ DeclaredInjectionExpansion)"]
    Comp --> Proj
    Proj --> Pool["NormalizedRulePool (共享条件池/函数池/索引切片)"]
    Pool --> Static["StaticTableProjection (规范化权威静态模型)"]
    Static --> Sim["场景测量与按需黑箱试抽"]
    Static --> Wire["四层网络读模型 (索引 / 详情 / 说明 / 测量增量)"]
    Sim --> Wire
```

**编译产物上下文无关**：同一个子表在不同父表引用点拥有不同的前置条件与函数链，因此编译层只记录“本表直接路径 + 引用位点”，不缓存展开后的子表结果，而是在投影期沿实际路径拼接父表条件与函数链。

### 2.2 概率模拟与按需请求分流

```mermaid
flowchart TD
    Boot["服务端启动 / 重载"] --> Build["建立目录与预计算完成度索引"]
    Unlock["登录恢复 / 脏表解锁"] --> Prewarm["登记待预热集合 (新解锁与最近遇到优先)"]
    Prewarm --> Idle["空闲 tick 低频绑定 1 表 → 查场景测量磁盘区"]
    Idle -->|"测量磁盘命中"| Publish["直接发布共享基准 (零求值)"]
    Idle -->|"测量磁盘未命中"| Low["低并发入 LOW 队列"]
    Req["玩家打开表或切场景"] --> Handler["ScenarioSimulationHandler (限流 + 参数校验)"]
    Handler --> Catalog["SimulationConstraintCatalog 逐项核验"]
    Catalog -->|"越权或代次过期"| Reject["返回 ScenarioRequestRejectedPayload"]
    Catalog -->|"当代内存或磁盘证据齐备"| Hit["直接派生 ScenarioMeasurementDelta 单播"]
    Catalog -->|"未命中"| High["合并或提升入 HIGH 队列"]
    High --> Exact["精确求值与按需黑箱试抽"]
    Low --> Exact
    Exact -->|"候选与数值完整"| Done["发布终态并按准入条件分区落盘"]
    Exact -->|"缺口可纯执行"| Sample["有界抽样补算"]
    Exact -->|"保留可证范围"| Done
    Sample --> Done
```

## 3. 关键类

| 类 | 职责 |
|---|---|
| `LootTableSourceSnapshot` | 从实际注册表读取生效表并提取目录语义，供建图和冻结调用计划共用 |
| `LootTableReferenceGraph` | 直接子表、可达集、子树与强连通环（SCC） |
| `RuntimeLootLinks` | 声明钓鱼门槛和平台引用边的目录形态 |
| `LootRuleSet` | 将同一有序修改器链投影为目录候选、引用边与求值输入 |
| `LootTableCompiler` | 将单表目录语义编译为上下文无关的 `CompiledLootTable` |
| `LootParseUtil` | 条件分析、函数链拼接与表类型规范化的唯一实现 |
| `LootTableProjector` | 沿引用图链接编译产物（首跳归属、条件继承顺序、函数继承与签名降级） |
| `Probability` | 概率证据与条件提示，构造即执行不变量校验 |
| `CatalogQueryIndex` | 子树物品集合等跨表聚合查询的唯一入口 |
| `LootResultSignature` | 玩家进度匹配与存档持久化的物品身份核心 |
| `LootProbabilitySimulationWorker` | 双优先级调度、后台规则求值、主线程发布与代次校验 |
| `SimulationConstraintCatalog` | 为当前调用签发独立条件、互斥场景组 `ExclusiveScenarioGroup`、工具与附魔上限，按需校验完整输入 |
| `ConditionSemantics` / `ScenarioConditionEvaluator` | 冻结叶子事实并解释完整条件树，供场景阅读与推荐回验使用 |
| `ScenarioBranchCatalog` | 同源派生展示分支与完整候选路径，绑定内容版本内的分支引用及原始注入来源 |
| `RecommendationSolver` | 在请求范围内沿树构造需求，搜索相关工具/附魔与幸运，返回输入及路径见证或明确终态 |
| `PathHintAnalyzer` | 静态获取提示生成与「基准测值 → 展示模型」派生 |
| `JournalProbability` | 考古笔记概率卡片、Tooltip 与排序 |
| `ArchaeologyLootInjectors` | 全局平台注入器单例 |
| `ModLootConditions` | 自定义条件类型注册与展示描述符绑定 |

## 4. 目录数据结构与概率类型

### 4.1 共享目录读模型

[`LootTableCatalog`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/catalog/LootTableCatalog.java) 定义跨 `journal`、`network`、`client` 与 `command` 模块共用的只读数据模型：

```mermaid
classDiagram
    class TableDefinition {
        +ResourceLocation id
        +Component displayName
        +String type
        +List~ItemDefinition~ items
        +EvaluationStatus evaluationStatus
        +List~ResourceLocation~ childTables
        +List~ChildTableProbability~ childTableProbabilities
        +boolean possibleUnlisted
    }
    class ItemDefinition {
        +ResourceLocation id
        +Component displayName
        +Component tooltipHint
        +Probability probability
        +LootResultSignature signature
        +List~LootAcquisitionPath~ acquisitionPaths
        +Set~LootOriginKind~ origins
    }
    class LootAcquisitionPath {
        +ResourceLocation sourceChildTable
        +ResourceLocation sourceItemTag
        +List~LootConditionInfo~ entryConditions
        +List~LootConditionInfo~ inheritedConditions
        +FunctionUncertainty functionUncertainty
        +boolean luckAffected
        +LuckGate luckGate
        +List luckRequirements
        +List~LootFunctionInfo~ functions
    }
    TableDefinition "1" *-- "*" ItemDefinition : items
    ItemDefinition "1" *-- "*" LootAcquisitionPath : acquisitionPaths
```

- **`origins`**：同一签名可兼有静态表、模组集成和运行时发现来源，对应 `STATIC`、`MOD_INTEGRATION`、`UNKNOWN_RUNTIME`。
- **`sourceChildTable`** 记录当前路径首个保留子表。`inlineSource` 记录直接在宿主目录展示的注入来源。物理调用与路径上的条件、函数及幸运约束为最终产出概率提供依据。

### 4.2 结果证据与输入状态

`Probability.Evidence` 表示精确值、保守区间、已知规则基准、条件估算、回放抽样的命中与完成次数，以及带原因的未知结果。场景测量磁盘区和单表测量增量回执共用这些证据类型。表级 `EvaluationStatus` 表示待计算、已完成或失败。已完成的表允许为空或全部为未知。[呈现规则](../internals/loottable-functions-and-display.md)

目录按调用提供默认场景和已签发选项。场景栏摘要使用当前选择，网格卡片与 Tooltip 读取同一输入的证据。测量包含隔离条目时，`ScenarioMeasurementDelta.excludedEntries` 驱动表级提示，受影响的目标保留未知证据。[场景签发](../internals/loottable-mechanics.md#32-条件组合模型与按需规划-simulationscenarioplanner) · [呈现规则](../internals/loottable-functions-and-display.md)

## 5. 收录范围与自定义表名

[`LootTablePattern`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/catalog/LootTablePattern.java) 解析配置中的追踪前缀与精确排除规则：

| 语法 | 匹配语义 | 示例 |
|---|---|---|
| `namespace:path` | 限定命名空间 | `minecraft:gameplay/fishing` |
| `path`（裸路径） | 匹配任意命名空间 | `archaeology/` |
| 以 `/` 结尾 | 前缀匹配 | `archaeology/` 命中全部考古表 |
| 不以 `/` 结尾 | 精确 ID 匹配 | `minecraft:chests/buried_treasure` |

`LootTrackingRules.BUILTINS` 定义内置规则。世界以附加规则扩展收录根表、按标识禁用内置规则，或以完整表 ID 排除根表。有效收录根表建立顶层入口，目录投影沿其可达路径确定保留子表和折叠宿主。同一表的顶层和子表入口共用表 ID 与进度。精确排除改变顶层收录资格，仍可按引用路径归入父表。 [目录构建](../internals/journal-catalog-build.md) · [分类规则](../../api/journal-categories.md)

钓鱼分类默认直接收录「钓鱼（总表）」和「泥底打捞」。泥底打捞的群系分支沿父表引用收录。

### 追踪管理与自定义名称

- **权威表集合**：候选清单仅取服务端 `ReloadableServerRegistries` 中已注册的战利品表（排除 `entities/` 与 `blocks/` 前缀），编辑权限和配置作用域见[配置与联动](../foundation/config-and-integrations.md#22-配置界面与热重载)。
- **补充名称**按语言与完整表 ID 保存在实例配置 `config/unsuspiciousblock/loot_table_lang/<language>.json`。客户端按当前语言资源、当前语言补充、英语资源、英语补充、默认显示名的顺序解析。资源包继续使用既有翻译键。新版写盘时将可唯一归属的旧键转换为完整 ID，未归属键保留供人工指定。旧世界文件按语言导入后记录完成标记。
- **名称编辑与导入**按表 ID 和语言保存草稿，逐项校验预期值并返回现值与结果。每种语言独立原子替换。界面与查询使用同一客户端名称解析和刷新版本。

## 6. 战利品注入与自定义条件

### 6.1 平台差异化注入

[`ArchaeologyLootInjectors`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/injection/ArchaeologyLootInjectors.java) 提供统一注入接口（Fabric 实现位于 `fabric/.../loot/`，NeoForge GLM 位于 `neoforge/.../loot/`）：

| 平台 | 真实掉落接线 | 生效概率规则 |
| --- | --- | --- |
| Fabric | 表加载事件与刷扫替换 | 生效表与已声明的替换操作 |
| NeoForge | Global Loot Modifier | 生效表与实际顺序的已建模修改器 |

真实掉落通过 Loader 执行。具名引用从已注册的生效表条目读取，数据包覆盖和加载事件的改动随表本身参与解析。NeoForge GLM 规则按活跃实例的遍历顺序捕获，内置子表追加经过功能旗标筛选和分栈。NeoForge `AddTableLootModifier` 通过公开 `table()` 入口建模，目标表进入同一生效表快照，因此其中的原版条件、谓词引用与函数沿原版解析路径处理。其他 `IGlobalLootModifier` 的公开契约仅保证 `apply` 与 `codec()`，其 Codec 字段不足以表达通用列表操作；类型模板或实例声明需显式将已知目标表映射为调用，未建模操作保留为不透明效果。原生引用和 GLM 调用记录各自的源表、目标、位置及抽取方式。目录进度按表 ID 共享，场景页使用当前签发调用的宿主、路径与作用域。 [调用位点](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/graph/LootCallSite.java)

NeoForge 端由 `NeoForgeLootPipeline` 按 Loader 活跃实例顺序接管全部 GLM，并按追踪闭包懒激活执行五层解析管线：

1. **Phase 0（外层条件与表域收窄）**：由 `NeoForgeLootOuterConditions` 与独立条件语义管线 `NeoForgeLootConditionSemantics`（含官方 `ModConfigs`/`ModConfigSpec` 只读配置查询 `NeoForgeLootConfig`）解析 `LootModifier` 基类外层条件，先求 `TableScope` 并裁剪不命中当前追踪闭包的修改器；`IGlobalLootModifier` 自定义实现未继承该基类时没有可统一读取的外层条件数组；`NeoForgeLootCodec` 仅在后续层级实际读取字段时惰性编码一次并在当前代次内复用。
2. **Tier 0（内置直读）**：`NeoForgeLootBuiltins` 通过 `table()` 建模 NeoForge 原生 `AddTableLootModifier`。本模组修改器通过 `NeoForgeLootRuleSource` 提供同一 `RuleBranch` 模型。
3. **Tier 1（公开 Java SPI）**：`LootSemanticsRegistry` 按注册类型与 `mod_version_range` 匹配显式注册或 `ServiceLoader` 发现的提供方。由提供方签发条件语义与动态状态依赖；未获签发且无法静态解析的条件交由自动**条件试探**处理，不要求提供方先行声明试抽合同。
4. **Tier 2（Codec 类型模板）**：`NeoForgeLootTypeTemplates` 加载 `loot_modifier_types` Schema v1 模板，按字段契约与条件分派产出复用领域模型。
5. **Tier 3（实例声明与叠加层）**：`LootRuleDeclarations`（协同 `LootRuleV5Parser`、`LootRuleDocument`、`LootConditionCombiner` 与 `LootDeclaredEffects`）单次扫描 `loot_modifier_rules` Schema v5，`standalone` 独立定义完整领域语义，`overlay` 叠加补充外层条件绑定、场景假设或开放候选。
6. **Tier 4（最小爆炸半径回退）**：其余活跃修改器落为保留外层表域的 `OpaqueEffect`，将不确定性收束至命中表域内。

保留外层表域的 `OpaqueEffect` 在玩家打开受影响表时按需进入**黑箱试抽**：平台在隔离假人上分片调用该修改器，差分调用前后列表的栈级产物，把当步新增按物品与修改器来源登记为**类似物品**候选。完整有序回放用独立确认批估计终点，可比的**实机观测**按最终存活份额另列真实抽数，已发布的**参考基线概率**保持不变。服务端配置提供总开关与修改器／模组命名空间黑名单，触发熔断的修改器在当前资源代内降级为基线与实机观测。 [预算与熔断](../internals/loottable-mechanics.md#36-参考基线与按需黑箱试抽)

配置刷新采用事件驱动：NeoForge 入口在全部已加载模组的 Mod Event Bus 订阅 `ModConfigEvent.Loading` 与 `ModConfigEvent.Reloading` 推进配置修订号，并结合 `DynamicStateToken` 在影响已发布目录的输入实际变化时触发新代次。 [五层管线](../../../neoforge/src/main/java/com/meteorite/unsuspiciousblock/platform/loot/NeoForgeLootPipeline.java) · [条件语义](../../../neoforge/src/main/java/com/meteorite/unsuspiciousblock/platform/loot/NeoForgeLootConditionSemantics.java) · [实例声明](../../../neoforge/src/main/java/com/meteorite/unsuspiciousblock/platform/loot/LootRuleDeclarations.java) · [公开 SPI](../../../neoforge/src/main/java/com/meteorite/unsuspiciousblock/platform/loot/spi/LootSemanticsRegistry.java)

平台捕获模块向 `LootRuleSet` 提供携带纯领域模型 `Domain` 的有序规则。`LootHost` 绑定代表宿主的参数与角色；目录候选、调用位点和概率求值共用同一份 `RuleBranch` / `RuleEffect` 语义，求值按活跃顺序读取每条修改器收到的列表。 [数据包格式](../../api/loot-rule-declarations.md) · [规则模型](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/simulation/LootModifierRule.java) · [概率传播](../internals/loottable-mechanics.md#35-权重与有序修改器)

目录为生效规则直接给出的固定物品栈保留已量化的触发率与条件。只有物品身份、候选信息或触发仍待运行时确定的路径保留相应的未知状态。 [目录展开](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/injection/DeclaredInjectionExpansion.java)

精确求值从目标签名、来源及入口逆向推导列表观测，通过同一加权池计算所需的并集概率。子表入口观察子表回调送入父表函数前的非空产物。替换与过滤更新存活物品的来源，保留已发生的入口事件。 [列表投影](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/simulation/LootListProjection.java)

笔记读取玩家当前状态时，地点条件使用玩家服务端坐标和条件偏移。结构部件查询读取已加载的区块引用和起始区块。缺少所需的区块或条件涉及方块实体 NBT 时，未取得的结果保留原勾选状态。 [地点读取](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/simulation/LoadedLootLocation.java)

### 6.2 自定义条件

- `tool_enchantment` 表达 `enchantment`（必填）、`min_level`（可选，默认 `1`）与 `chance`（可选 `LevelBasedValue`）。 [条件定义](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/condition/ToolEnchantmentCondition.java)
- `loot_world` 表达地点条件使用的世界和原点取整规则，在规则声明与条件绑定中区分实体所在世界和掉落上下文世界。 [条件定义](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/condition/LootWorldCondition.java)
- Fabric 以 `RuntimeLootLinks.MUD_DREDGING_GATE` 构建钓鱼父表的注入池。NeoForge 在 `mud_dredging_fishing.json` 的 `neoforge:add_table` 外层 `conditions` 声明同一附魔门槛，仓库接线检查核对两端的父表、子表、附魔、最低等级和概率曲线。
- 考古笔记从生效的注入条件生成父表的子表入口说明、附魔等级选项及测量依赖。进入泥底打捞子表后，场景概率按该子表内容计算。
- **时序前提**：条件类型注册必须在 `UnsuspiciousBlockCommon.init()` 之前完成（见[架构总览](../foundation/architecture.md)）。未注册的条件类型会导致整张表 JSON 解析失败。

## 7. 函数规则

`LootFunctionInfo` 从表结构与预览上下文解析声明的函数、效果和条件，供考古笔记说明获取规则。 [函数与展示规则](../internals/loottable-functions-and-display.md)

## 8. 扩展点

- **调整收录范围或签名归并**。使用内置规则、世界规则覆盖、`signature_excluded_components` 或笔记物品身份标签。相关变化触发概率重算。 [签名策略](../internals/loottable-mechanics.md#21-物品级身份与实例态组件)
- **新增签名类型**。扩展 `LootResultSignature.SignatureType` 与 `fromStoredKey`。目录专用签名随目录代次重建。已有收集记录的签名语义变更由 `JournalNbtMigrator` 在持久化边界迁移。
- **新增战利品条件 / 场景控制类型**：在 `ModLootConditions` 注册类型，并在 `LootConditionHandlers` 统一登记描述器、能力标识与所需上下文参数；需受代表场景控制的叶子条件须登记 `SCENARIO` 能力并在生效规则的编译中读取场景赋值。
- **新增函数描述或预览**：在 `LootFunctionHandlers` 注册 `LootFunctionDescription` 与可选 `LootFunctionPreview`，通过 `withSemantics` 提供类型化策略，并在 `en_us.json` / `zh_cn.json` 同步 `function.*` 键（详见[战利品表函数与展示规则](../internals/loottable-functions-and-display.md)）。
- **新增模拟参数旋钮（四处同步扩展）**：`ScenarioParams` 加字段 → `SimulationInputKey.of` 按固定顺序编码 → `SimulationConstraintCatalog.resolve` 加校验 → `SimulationProfile` 加 `withXxx` 并在 `ScenarioParams.applyTo` 套用。
- **新增第三方 GLM 或自定义条件联动**：优先通过 `loot_modifier_types`（Schema v1）、`loot_modifier_rules`（Schema v5）或 `loot_condition_descriptions`（Schema v2）数据包声明；需读取外部模组公开配置或非 Codec 状态时实现 `LootModifierSemanticsProvider` / `LootConditionSemanticsProvider` 并经 `LootSemanticsRegistry` 注册；管理员可使用 `/usb journal catalog glm profile | inspect | export-draft` 采样真实运行期行为并向 `config/unsuspiciousblock/glm_drafts/` 导出待审校草案。 [规则数据包与 SPI](../../api/loot-rule-declarations.md)
- **调整平台注入器或开发调试表**：Fabric 端实现 `ArchaeologyLootInjector` 并在初始化注册；开发核对表放入 `archaeology/debug/` 并通过 `LootDebugMode` 开关验证。

## 9. 约束与陷阱

- **禁止从原始 JSON 重建模拟表**：必须从服务端 `ReloadableServerRegistries` 读取运行时表，否则会丢失 Fabric `LootTableEvents.MODIFY` 修改。
- 主线程捕获生效规则和发布结果，后台工作线程计算已绑定场景的隔离规则。
- **空 `type` 等价于 `generic`**：判断 `paramSet` 时遵循原版缺省语义，避免误伤未显式写 `type` 的第三方模组表。
- **不可用 `stack.has(ENCHANTMENTS)` 判定附魔**：工具默认携带空组件，应使用 `isActuallyEnchanted`。
- **概率与注入门槛由服务端派生**。客户端根据冻结事实即时阅读场景分支，显示路径中的声明触发率，并用未知占位表达尚未计算的选择。
- **按调用交付测量**。服务端按调用和规范输入保存当代结果，核对玩家当前进度后单播。共享目录提供静态成员和启动引用。[测量缓存](../internals/loottable-mechanics.md#5-结果缓存与失效机制)
- **函数条件不并入物品掉落条件**：函数自身条件只决定效果是否生效，不阻塞基础物品掉落（可能改变物品身份的变换除外）。

## 10. 相关文档

- [战利品表机制细节](../internals/loottable-mechanics.md) —— 解析管线、签名、场景规划、调度与缓存失效
- [战利品表函数与展示规则](../internals/loottable-functions-and-display.md) —— 静态规则描述、执行捕获、展示派生与调试模式
- [笔记目录构建细节](../internals/journal-catalog-build.md) —— 整代原子构建、快照摘要与按需同步
- [考古笔记系统](journal.md) —— 上层目录管理、进度与追踪入口
- [附魔系统](enchantment.md) —— `ToolEnchantmentCondition` 与泥底打捞玩法
- [配置与第三方联动](../foundation/config-and-integrations.md) —— 追踪配置与 Lootr 兼容
- [网络与同步](../foundation/network.md) —— `CatalogStreamCodec` 与通用协议限制
- [Mixin 边界与接线](../foundation/mixin.md) —— 嵌套观测与条件捕获 Mixin
- [客户端与 GUI](client-ui.md) —— 目录网格、场景页面与管理界面
- [笔记分类格式](../../api/journal-categories.md)
