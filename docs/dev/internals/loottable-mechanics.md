# 战利品表机制细节

> 本文档说明战利品表子系统的底层实现：四层解析管线、签名与预览缓存、单输入模拟引擎与场景规划、主线程 tick 调度、结果缓存失效与按需请求链路。
> 本文件不参与主任务导航，由[战利品表系统](../subsystems/loottable.md)按需链接；函数规则描述、执行捕获与展示派生规则见[战利品表函数与展示规则](loottable-functions-and-display.md)。

## 1. 解析管线细则

[`ArchaeologyJournalCatalog.load`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/journal/catalog/ArchaeologyJournalCatalog.java) 按四层流水线构建静态目录：

```mermaid
flowchart LR
    Snap["1. capture 快照"] --> Graph["2. build 引用图"]
    Graph --> SCC["3. 追踪可达集 SCC 环排除"]
    SCC --> Compile["4. compile 单表编译"]
    Compile --> Project["5. project 沿引用路径投影"]
    Project --> Hash["6. 组装读模型 + 算每表哈希"]
    Hash --> Pub["7. 单个 volatile 原子发布"]
```

- **快照（`LootTableSourceSnapshot.capture`）**。从生效注册表读取表、池、条目类别和调用位点，并同步捕获各维度自然可生成群系（优先读取已加载 `ServerLevel` 与 `Registries.LEVEL_STEM` 的 `BiomeSource.possibleBiomes()`；当维度使用超平坦、单一群系、调试世界等受限或单群系生成器时，自动回退到 `Registries.WORLD_PRESET` 中 `WorldPresets.NORMAL` 对应维度的生成器，全部缺失或失败时回退全群系域）与表级自然生成地预设。目录、拓扑和概率编译共用这一结构，Codec 编码支持描述、依赖扫描和内容摘要。
- **引用图（`LootTableReferenceGraph.build`）**。直接边保留生效表的原生调用位置、平台声明边和通过透传核对的具名发现边。导航用的直接子表只包含存在的目标，排除自引用并按首次出现顺序去重。
- **环排除**：在收录根的初始可达集内，沿原生表调用计算强连通分量（SCC），将闭环成员移出目录并记录一次性告警。在原生、声明和发现边的并图上复用迭代 Tarjan，停用端点同属循环分量的发现边，再计算有效闭包。平台注入闭环中的原版宿主保留收录资格。
- **编译（`LootTableCompiler`）**。生效表结构转为上下文无关的 `CompiledLootTable`。具名调用保留为 `ReferenceSite`，投影结合调用位点的条件、幸运和函数上下文派生签名。原版备选条目按展开结果短路，候选权重随后由池处理。逐成员展开的 tag 为每个成员发出一张票并跳过 tag 条目的函数，整组展开使用一张票并应用条目函数。未知结构保留覆盖原因。 [目录预算与覆盖](journal-catalog-build.md)
- **投影（`LootTableProjector`）**：沿引用边拼接编译产物，落地三条投影规则：
  1. 首个保留子表和内联来源归属；
  2. 条件继承顺序（外层传入 → 本表累计 → 当前条目自身）；
  3. 函数链继承与签名降级。同一子表在多处以不同条件被引用时保留各自独立路径，不合并丢失上下文。
- **静态读模型**：`StaticTableProjection` 展平有效引用，并保留各物品身份的获取路径。通过注册表和投影的空表也可进入目录。

**条目展开**。组合条目按原版顺序决定哪些候选可交给池，候选权重随后生效。静态编译用概率条件的确定端点识别可达路径。序列在已知失败的条件处停止，并保留前序已交给池的候选。具名引用和内联表共享条目读取规则，完整外层门槛与函数链随调用传递。共享子表仅在同一宿主的目录来源、条件、函数链和幸运约束一致时复用展开。

**编译与投影解耦的原因**：同一张子表在不同父表引用点的条件与函数链各不相同，因此编译阶段绝不缓存展开后的子表结果，由投影阶段按引用路径实时合成，且条件分析、函数链拼接与多路径归并各自保持唯一实现（`LootParseUtil`、`ItemDefinitionAccumulator`）。

### 1.1 多路径物品提示合并

`ItemDefinitionAccumulator` 按组件结构去重同一物品身份的路径提示。物品 Tooltip 和详情页按路径展示数量。一致的数量可展示在卡片顶部，有差异的数量留在各自路径。数量摘要沿声明顺序组合已知的替换、累加和限制，受上下文影响的运算保留其规则说明。

## 2. 签名机制

[`LootResultSignature`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/signature/LootResultSignature.java) 将“目录物品定义”与“玩家实际获得的物品栈”绑定为一致的身份键：

```java
public record LootResultSignature(ResourceLocation itemId, SignatureType type, @Nullable String data) {}
```

| `SignatureType` | 语义 | 构造场景 |
|---|---|---|
| `PLAIN` | 物品身份卡，合并不单独呈卡的结果组件 | 无保留身份组件的产物 |
| `COMPONENT_EXACT` | 按可查找身份组件匹配 | 包含自定义名称、物品名称或药水内容的产物（`data` 存过滤后的组件 JSON） |
| `ENCHANTED_APPROX` | 附魔结果通配匹配 | 读取已有的附魔近似身份 |
| `ENCHANTED_RANDOM` / `ENCHANTED_LEVEL` | 历史附魔签名兼容值 | 读取旧数据时自动折叠为 `ENCHANTED_APPROX` |
| `APPROX_ITEM_ONLY` | 异常回退签名 | 组件编码失败等边界情况 |

### 2.1 物品级身份与实例态组件

目录、概率观测、实物记录和收集进度使用同一代物品身份。默认按物品 ID 归并。数据包为具体物品声明保留的组件，签名只编码这些组件。服务器将生效的名单随目录同步，并随调用请求冻结有效表、规则和身份策略。实物记录从产出栈投影，即使目录尚未发现对应变体。附魔、数量等获取信息由各路径提供。 [物品变体声明](../../api/loot-rule-declarations.md#物品变体声明) · [身份策略](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/signature/LootSignaturePolicy.java)

`signature_excluded_components` 收窄该代生效的身份名单。产出身份取最终物品与名单中的组件补丁。先写入组件再改变物品身份时，求值保留可被后续规则或目标物品身份读取的值。

### 2.2 稳定存储键与附魔判定

- **存储键格式**：`toStoredKey()` 生成形如以下文本的持久化与网络键（`fromStoredKey()` 对不带 `usb_sig|` 前缀的旧键按 `PLAIN` 兼容读取）：
  ```text
  usb_sig|TYPE|itemId|base64(data)
  ```
- **附魔判定陷阱**：原版工具默认携带空的 `ENCHANTMENTS` 组件，`isActuallyEnchanted(stack)` 必须检查 `stack.isEnchanted()` 或非空 `STORED_ENCHANTMENTS`，不能使用 `stack.has(DataComponents.ENCHANTMENTS)`。

### 2.3 预览栈与缓存

`createPreviewStack()` 根据签名重构用于展示或匹配的 `ItemStack`。由于 `COMPONENT_EXACT` 需将 JSON 文本解码为组件补丁且成本较高，[`LootResultPreviewCache`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/signature/LootResultPreviewCache.java) 在掉落追踪、容器追踪与菜单快照三条热路径共享缓存预览栈（由签名值唯一确定，仅在数据包重载时清空以控制内存）；单表模拟工作器内部仍持有独立的无锁 `HashMap` 缓存以减少并发开销。

## 3. 概率模拟：引擎与条件规划

一次求值使用一个有效 `SimulationInput`，由环境口径、独立条件和单选成员的 ID、排除的模组命名空间及 `ScenarioParams` 组成。`ScenarioControls` 校验签发范围，剔除停用来源的独占条件并折叠与默认真值相同的明确选择。条件和成员为空时，场景键使用 `baseline`，否则使用 `cond:<摘要>`。排除来源追加 `+mods_off:<摘要>`，自然生成地追加 `+natural`，具体场景追加 `+concrete`。各摘要取对应规范排序列表的 SHA-256 前 16 个十六进制字符。

```text
scenario=baseline+concrete|luck=0.00|tool=minecraft:diamond_pickaxe|ench=
```

### 3.1 概率求值引擎 (`LootProbabilitySimulator`)

`LootProbabilitySimulationJob` 从已加载的表和平台修改器捕获规则。Fabric 使用加载期修改后的表以及考古替换规则。NeoForge 适配器按运行时顺序捕获已启用的修改器。`LootRuleSet` 按实际命中表签发可独立排除的外部来源，编译器依该表的有效选择筛选根表修改器。Fabric 加载事件写入的池随生效表求值。子表调用保留 raw 语义，内置追加执行功能旗标筛选与分栈。

顶层预览通过 `LootHost.representative` 按表类型、玩法路径或原版参数集绑定代表宿主。钓鱼、刷扫、淘洗和容器使用各自的原点、工具和实体角色。其他必须提供 `ORIGIN` 的参数集绑定原点存在性，其余参数按实际可知程度保留。通用表缺少可绑定的宿主事实时使用未绑定预览。沿具名调用执行时按调用方式保留或重建宿主。

容器与原版刷拭实际使用 CHEST，工具缺省。钓鱼使用 FISHING，原版将鱼钩作为 `THIS_ENTITY`，NeoForge 还将鱼钩所有者绑定为 `ATTACKING_ENTITY`。泥底打捞继承钓鱼父表的上下文。偏移与世界谓词的场景事实由 `LootEnvironment` 绑定。

静态求解缺失且提供方签发试验契约时，`LootConditionTrials` 使用原版上下文执行条件。工具取场景栈的私有副本，随机源由试验持有，NeoForge 查询 ID 由平台写入。已确认缺省的参数保持缺省。需要实际实体、原点或方块状态的条件须先取得对应值。采样命中率作为经验门控参与数学求值，零命中保留估算身份。

```mermaid
flowchart TD
    Input["表 ID 和场景输入"] --> Compile["捕获生效规则与场景"]
    Compile --> Exact["计算至少出现一次的边际概率"]
    Exact -->|"状态预算耗尽且规则可执行"| Sample["在捕获规则上执行有界抽样"]
    Exact --> Result["SimulationMeasurement"]
    Sample --> Result
    Result --> Publish["按目录代次提交"]
```

池内以本轮通过条件的候选总权重为分母。独立重复抽取与多个池使用未命中概率递推。签名匹配、组内去重与分组联合命中均从最终物品计算。保留子表入口统计通过物理调用路径抵达该入口并产生非空结果的机会，独立子表页使用自身场景。

探险地图可为目标结构设置搜索成功或失败的假设。搜索在代表宿主可用且前提未指定时，受影响的地图签名保留未知，并记录结构事实缺口。概率任务处理虚拟产物，真实结构查找、地图编号与地形预览留在玩法路径。已知随机分布按质量求和发布单点，确认有随机抽取且仅能界定其分布时才发布区间。

### 3.2 条件组合模型与按需规划 (`SimulationScenarioPlanner`)

概率引擎从生效表提取 `all_of / any_of / inverted` 及其条件顺序，并将场景事实绑定到已捕获的条件。静态阅读和推荐沿用同一条件身份。

- **逻辑与展示分离**：`LootConditionInfo` 的 `ALL / ANY / NOT / LEAF` 与 `logicChildren` 表达原树，`ConditionDisplayRow` 只负责文本。`ScenarioConditionEvaluator` 用同一份 `SimulationInput` 一次折叠整树；条件与附加门槛按顶层 AND 合并，幸运门槛独立核对。类别只用于说明可调参数。
- **冻结叶子事实**。条件处理器签发 `ConditionSemantics`，供概率编译和场景提示读取，并经 `CatalogStreamCodec` 传输。工具叶子分别读取普通附魔和存储附魔组件，场景覆盖作用于普通附魔。固定与 uniform 门槛保留原版浮点支持集。爆炸半径和攻击者装备按代表宿主可提供的事实绑定，无法确定的事实保留原因。
- **随机支持与未知**：`random_chance`、`tool_enchantment`、`table_bonus` 保存概率或等级曲线，正向判断 `p > 0`、反向判断 `p < 1`，超出档位的 `table_bonus` 沿用末档。求值传播极性与 Kleene 三值，已知短路保留，未解释规则只影响依赖它的路径；阅读与推荐均使用支持集，不抽签。页面据此区分阻塞、存在机会和未知，函数保留项单独展示。

| 条件类型 | 实际模拟处理 |
|---|---|
| `location_check`、`weather_check`、`time_check` | 可划分的维度、群系、天气与时段按物理读取轴签发互斥选项，分支真值由当前场景的可达域推导 |
| `entity_scores` | 规则编译读取已规范化的场景条件赋值 |
| `match_tool`、`tool_enchantment`、`table_bonus` | 由宿主参数与场景工具栈解释，按生效附魔选择概率档 |
| `block_state_property`、`damage_source_properties`、`entity_properties` | 使用签发的场景赋值，未取得的事实保留未知 |
| 含结构部件的 `location_check` | 可选择位于部件内或外。两项均空时保留未知。读取当前位置使用已加载区块和结构起始区块。 |

- **环境候选投影**。`buildScenario` 为签发的环境条件建立真值。调用计划将玩家开启的设定绑定为宿主事实，供参数门槛、世界读取和函数共用。容器使用玩家开启场景，玩家可显式选择无玩家触发。
- **条件作用域与身份**。`planConditions` 从当前表直接路径、折叠进当前表的路径及其函数条件提取选项。保留子表在父表仅贡献入口门槛，子表内部条件由子表调用签发。适用修改器的条件及影响总权重的候选也参与签发。`ConditionIdentity` 从注册表上下文和规范 JSON 生成稳定 ID。共享条件合并来源归属，任一归属开启时生效。
- **互斥物理维度**。`ExclusiveScenarioGroup` 按世界角色、读取轴、坐标偏移与取整方式组织物理读取，并将零偏移的容器上下文地点与场景可绑定的 `THIS_ENTITY` 地点（兼容 `floor` 与 `truncate` 取整）归并为同一逻辑维度/群系轴，其余实体角色或非零偏移维持独立分组。每个单选组携带来源归属 `owners` 与玩家前提标记 `requiresPlayer`，当全部归属被排除或显式关闭玩家触发时自动停用。对已签发谓词真值相同的维度、群系、天气或时段合为一个分区（具有不同生成器群系域的已知维度分别签发）；存在活跃维度单选组且所选维度具备有效生成器数据时，`ScenarioWorldConstraints` 对跨维度不可自然生成的群系实施硬约束（无维度组、维度组未激活或维度缺少生成器数据时放行），并在默认输入、切维度与偏好恢复时对齐到首选可达群系分区。自然生成地 `NATURAL` 仅对实际入口 `Kind.ENTRY` 生效，纯表内预览 `Kind.PREVIEW` 与沿第三方父表下钻的子表不套用原版子表自身预设；仅限维度的自然预设在求值与前端分支推导时自动按该维度可达群系收窄 `BIOME` 域，同时保持面向界面的显式自然群系摘要简洁。默认使用 `NATURAL`（有预设）或 `CONCRETE`。独立前提在具体场景使用二态开关，可明确设定的其余前提保留「满足 / 不满足 / 不限」三态。
- **同步与推荐**。`PlayerStateProbe` 读取当前维度、群系、天气与时段，将实际值归到已签发分区并提交具体场景；当玩家位于当前维度生成器可达集之外的非常规群系时，保留当前维度并平滑回退至该维度的首选可达群系分区且附带提示。读取不到组成员时沿用已有成员或默认项。推荐仅搜索能影响目标路径的活跃场景组，再用完整条件树回验。
- **分支范围与路径见证**：`ScenarioBranchCatalog.Plan` 同源派生展示分支和完整候选。展示同义去重合并候选集合，原始 `sourceKey` 区分同名注入来源；`CatalogGeneration` 保存本代索引。`BRANCH` 只搜索该引用的集合，`ITEM / CHILD_TABLE` 可选目标的任意候选。空子表入口保留入口条件；纯运行时观测分支没有可规划路径，tag 分支保留目标级候选并说明分支推荐能力。成功返回分支、实际目标、物品签名与 pathId；引用在 generation/hash 所属内容版本内有效。
- **结构化有界搜索**。`RecommendationSolver` 先检查当前有效输入和活跃路径，再搜索同范围内需要启用来源的路径。沿 `ALL / ANY / NOT` 惰性生成需求，AND 排除真假冲突，OR 保留替代项。工具、附魔和幸运只搜索需求引用的维度，并按完整条件树和 `LuckSpec` 回验候选。

搜索终态为 `FOUND`、`NO_CANDIDATE`、`UNSUPPORTED`、`BUDGET_EXHAUSTED`；未知诊断保留条件身份或幸运原因。推荐只提供可核对的输入见证，实际掉落与数值概率由显式模拟产生。

### 3.3 逐路径幸运门槛 (`LuckGateAnalysis`)

[`LuckGateAnalysis`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/analysis/LuckGateAnalysis.java) 基于编译期采集的 [`LuckSpec`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/analysis/LuckSpec.java) 计算每条获取路径的最小幸运门槛（独立保存在 `LootAcquisitionPath.luckGate`，不跨不同获取路径合并，但沿单条引用链经 `analyzeMergedPath` / `analyzeChain` 向上传递父级池与 `ReferenceSite` 的解锁及 `rolls == 0` 门控门槛）：

1. **原版真实公式**：同时校验权重竞争 `max(floor(weight + quality * luck), 0) >= 1` 与额外抽取 `floor(bonus_rolls * luck) >= 1`。
2. **共用幸运网格**。场景输入、门槛比较与推荐候选共用 `0.01` 网格。分析以原版浮点公式二分搜索首个满足的网格点。物品路径和子表入口按步位判定门槛，原始公式继续使用浮点值。
3. **启用门槛与奖励抽取**。基础抽取为零时，首次奖励抽取的门槛参与路径启用判定。基础抽取为正时，奖励抽取门槛用于提示额外抽取。负 `quality` 造成的上限标记为“区间受限”，动态 `bonus_rolls` 保留为未知。
4. **编译期采集细节**：原版缺省 `bonus_rolls` 等于常量 `0`；`group` 与 `sequence` 的子节点不参与权重竞争，其 `weight` / `quality` 按缺省值处理。

### 3.4 嵌套子表

子表地址由实际抽取入口与完整的物理调用链组成。入口事件在子表向父层送出非空产物时记录，父表卡片取同次抽取中多个对应调用的并集。进入详情后按所选调用上下文重新计算子表内概率。父表最终概率继续经过外层函数和允许生效的有序 GLM。实际获取来源由 `NestedLootTableMixin` 记录。

### 3.5 权重与有序修改器

原生函数依声明顺序处理同一栈。求值仅跟踪后续函数会读取的组件及目录身份声明。后续只观察产物是否出现时，同一物品的正数量状态归并。已知只写组件的函数在扫描证明这些组件与后续观测无关时可直接跳过。组件数值未知时，物品 ID 的出现事件仍可求值。 [原生函数求值](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/simulation/LootProgramEvaluator.java)

固定权重池直接汇总产出观测。组合条目先按原版控制流计算候选分支的权重与产出质量。所有正权候选都必然命中同一组观测时，这组观测共用候选池非空的概率，其他观测的概率为零。其余随机候选池对前缀总权重传播概率，再反向求各状态的期望权重倒数，得到各分支的选择质量并合入物品、入口及分组事件。同一候选的所有观测共用选择质量。状态转移和合并仍受单池预算约束。无法解释或超预算的规则保留可证区间或原因，可纯执行时以完整有界批次补充抽样证据。

求值按池收集池门槛、条目和生效函数的局部事实，优先消解会共同改变候选资格的事实。各池、子调用与修改器之间共享的相关事实在预算内共同绑定，子表内部独立事实在子表自己的池内求值。无法共同绑定的跨池读值按保守边界合并。

已确定资格和权重的候选保留分母占位。候选资格或权重未知时，该池的相关目标保留缺口。回放按目标保留所在池的竞争票、修改器读写和具名调用依赖，再执行完整的有界批次。彼此独立的池可各自发布数值证据。

编译器在静态求解后为仍需试探的条件登记输入。合取遇恒假、析取遇恒真、池无有效抽次或无可用票时，撤销相应子树的请求。顶层条目只保留参与竞争的票，组合内部保留零权成功对备选和序列的短路作用。仅查询最终产物且列表操作均可解析、没有子表调用时，逆向扫描以最后一次无条件整体替换为界，跳过该操作之前的试探。子表入口、黑箱发现和未知读写保留前缀。

条件试探要求服务端信任精确匹配提供方、类型和版本。仅对受信契约查询原生参数，拒绝未声明读取、缺参和世界访问。组合与引用仅按叶子准入。

同一目录代次按条件实例、宿主、工具、参数绑定、查询表和幸运值复用读数。工作器按裁剪后的顺序执行，时间片耗尽时保留当前请求、随机流和抽数。全部请求完成后重新绑定区域，再交给后台求值。无随机调用且连续同答时走快速路径，结果仍为估算。运行时异常隔离到本输入，链接错误和断言错误停用当前代次的条件实例。显式试探合同的依赖、查询表和幸运读取声明与条件语义一同进入测量指纹。

NeoForge 可通过隔离黑箱试抽发现不透明 GLM 的候选，正常根抽取独立记录实机发现。

服务端按代表宿主、已签发事实和有限注册域细分环境。维度和天气读取保留世界角色，群系读取还保留原点偏移和取整方式。自然环境预设在同源位置约束维度与群系。环境先按维度和天气切分，再对仍可能触发的分支按群系切分。达到区域预算时，其余读取保留未知。原版表、具名调用和有序修改器在同一区域共用世界事实。求值结果按物品签名、来源组和子表入口取跨区域包络。无可达环境使用原因状态，抽样消费可完整重放的单一区域程序。

目录签发条件的有限域供两端校验。肯定选择收紧同一读取的允许集合，否定复合条件保留各项可使合取为假的取值。场景资料和推荐从该约束推导可证真值，剩余情况保留未知。 [场景约束](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/simulation/ScenarioWorldConstraints.java)

NeoForge 修改器沿 Loader 的活跃实例顺序应用。每条分支表达追加、替换、移除、加权单选、有序具名抽取或不透明变更。同一子表的重复引用具有独立地址，入口概率保留同次抽取的共同条件和联合事件。调度和引用区分 `MODIFIER_RAW`、`MODIFIER_SPLIT_RAW`、`MODIFIER_FRESH_RAW` 与走完整 GLM 管线的 `MODIFIER_FULL` 调用。泥底打捞由原生 `add_table` 以 `MODIFIER_SPLIT_RAW` 调用，沿原版分栈出口追加掉落。 [平台接线](../subsystems/loottable.md#6-战利品注入与自定义条件)

NeoForge 管线输出的每条 `LootModifierRule` 均封装为平台无关的领域模型 `Domain`（携带 `RuleProvenance` 来源层级与语义版本、`TableScope` 适用表域与 `BranchModel` 分支结构）。`BranchModel` 区分顺序执行（`Sequential`）与互斥单选（`Exclusive`，含显式 `noOpMass`）；每条 `RuleBranch` 组合表域、输入前置测试、上下文需求（`ContextRequirement`）、条件列表、触发规格（`TriggerSpec`：`ExactChance`、`BoundedChance`、`WorldFact`）与纯语义效果（`RuleEffect`：`NoOp`、`AppendItems`、`ReplaceAll`、`RemoveItem`、`WeightedSelect`、`InvokeTable`、`OpaqueEffect`）。 [规则模型](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/simulation/LootModifierRule.java) · [程序编译](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/simulation/LootProgramCompiler.java)

场景绑定后，外层随机条件与 `BoundedChance` 对单次修改器调用提供保守触发上界：已证无动作或与可达效果互斥的质量保留原列表；只追加的 `OpaqueEffect`（`APPEND_ONLY`）保留已有掉落的出现下界；可能破坏列表的路径（`REPLACE_OR_CLEAR` 或 `ARBITRARY`）按触发上界扣除保守概率质量；封闭替换候选可收紧原有产物的上界。其中未建模回退（`OPAQUE_FALLBACK`）在输出证据时统一折叠为 `UNMODELED_MODIFIER` 未知标记，不向玩家发布最坏情况区间。修改器分支的触发、操作或权重无法确定时，求值隔离受影响目标并保留携带修改器 ID 与解析阶段的未知证据，其余分支继续按活跃顺序计算。 [考古笔记概率呈现](loottable-functions-and-display.md)

[`StaticLootConditions`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/simulation/StaticLootConditions.java) 在同一资源代按条件实例冻结原版、平台、条件 SPI 与数据包声明的归属。合取、析取与取反共享叶子的残差、活跃和潜在表域、触发上界及动态依赖。组合与引用只允许叶子申请试探。overlay 替换外层谓词后重新归约最终数组，发布表域与状态监听均取该结果。

`LootRuleSet.effectiveBranches` 为每个规则与查询表保留原始分支位置、合并条件、确定性和可达票位。工具能力在域内保持未知，取反后也保留候选。场景与装备前提由 `RuleBranch.prerequisites` 显式提供，`BranchNotes` 仅含展示说明与完成度资格。`LootProgramCompiler` 结合宿主、环境和试探结果编译 Gate，外层随机门槛在同一次修改器调用中共享。加权选项按可用项的权重归一化。

场景测量按生效分支、求值前提与效果输入生成指纹。黑箱试抽独立匹配表内容、有序修改器链和整条回放链依赖的场景参数。派生分片按各自格式版本判定未命中，见证账本独立按真实结构复核。 [测量输入](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/simulation/MeasurementInputs.java)

概率依据原版表、已建模的有序修改器、可重放抽样与各自的覆盖缺口求值。声明补充的量化分支、开放候选与外层条件绑定在匹配的表域内参与目录展开与概率传播。抽样消费已绑定的场景与冻结规则，只保留目标依赖能够完整重放的程序。一次抽取按最终列表是否保留目标计一次命中，完整批次发布命中数和抽取次数；缺失场景事实、相关操作不可重放或抽样预算耗尽时保留已有区间或未知。 [规则声明](../../api/loot-rule-declarations.md) · [列表投影](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/simulation/LootListProjection.java)

相同的条件区间跨地点合并时保留其原因。已证明的地点分区改变概率边界时可发布地点区间。带装备要求的路径若仍取决于玩家状态，受影响目标保留对应原因。 [考古笔记概率呈现](loottable-functions-and-display.md)

#### 作者条件诊断

本地服务端控制台执行 `/usb journal catalog conditions report`，可追加 `table <id>` 或 `type <id>`。文件写入游戏目录的 `config/unsuspiciousblock/conditions/`。按表、结构位置与类型定位实例，摘要只用于比较稳定的条件内容。目录发布时冻结条件位置和解析来源。函数描述、引用、规则筛选与场景编译共用本代条件解释，纯表匹配、工具能力、独立概率和未知残余分别求值。导出只读取已发布快照，重载换代时丢弃未提交的文件。报告覆盖已编译表，截断由 `truncated` 标识。

### 3.6 参考基线与按需黑箱试抽

有效修改器链含未建模不透明修改器并把可求解目标拉低为未知时，求值同步计算排除这些修改器后的已知规则结果，发布为参考基线并记录被隔离的修改器标识，不附带最坏情况保守区间。基线保留底层证据是精确值还是条件估算，供两端区分展示；未在黑箱试抽中观测到删改的已知条目保留单点参考基线，纯新增及被实际改动的条目以黑箱试抽频率为准。发现候选和补充实机观测时保留已有数值及参考基线。 [参考基线](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/simulation/LootReferenceBaseline.java) · [ADR-0010](../../adr/0010-no-worst-case-intervals-for-unmodeled-modifiers.md)

黑箱试抽要求平台提供隔离执行能力，完整有序链内任一槽位被拒绝即跳过整次回放。已建模的规则仍按原顺序求值。

NeoForge 在隔离 `apply` 和实机调度中共用 [ChildCallTrace](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/simulation/ChildCallTrace.java)。只计直接调用，区分原始回调、分栈回调与完整调度。`FULL` 内部的原始抽取只消费一次入口标记。试抽按活动表对象拦截跨上下文重入，递归样本整抽丢弃。实机只提交调用事实，试抽物品与进度账本隔离。

注册表对象、宿主参数及查询表来源决定分解资格。回调前复制发射栈，按物品、组件、每栈数量核对原输入与发射栈的多重集之和是否等于输出。整槽透传时沿调用地址求解子表，RAW 使用原生输出，分栈调用包含功能旗标筛选，FULL 使用完整规则的已建模部分并保留排除项。修改器出现删减或改写时，受影响的目标直接使用已累计的完整终表事件。子表入口按实际非空抽次计数，后续过滤只影响终表。

[ChildProbabilityMath](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/simulation/ChildProbabilityMath.java) 在相容环境内按每抽的联合调用次数向量分层，空向量计入分母。给定向量，假设各次子抽独立，事件命中率为 $1-\prod_i(1-p_i)^{k_i}$。来源组使用非空率，类似物品使用物品 ID 命中率。宿主其他路径已命中的抽次贡献 1，其余抽次按子表命中率加权。各环境层分别选取合成值或终表频率，再取包络。子表缺项、未知或只有投影基线且终表已有正命中时，保留实际频率。

`BlackboxConfirmation` 从首抽起按群系和区域累计完整终表。空抽计入分母，迟到物品使用本层全部完整抽次。普通产物按最终物品 ID 归并，类似物品再区分注入模组。书与附魔书各自计数，同一物品的附魔词条和等级共用读数。基础表中同名物品的多个独立条目保留各自的测值，联合频率用于物品级读数。来源歧义分列确认和可能命中。`exploration_map` 在隔离作用域内按场景选择决定地图身份，尚未选择时记录两种可能身份，保留入口和来源命中。试抽期间跳过结构搜索与地图存档写入。

`BlackboxLootProbe` 轮询环境层，每个工作项共用 2,048 次完整抽取或 40 个实际推进试抽的服务端 tick，每 tick 软预算 4 ms。先达到的预算决定结束时点，单次原生调用返回后才可让出线程。第 256 抽可交付一次频率预览。发现新边后在下一个 256 抽边界或预算终点交付当前代次结果，目录换代后重新绑定调用地址。所有槽位均为全局规则、没有已知分解且前 128 抽无变化和子调用时，覆盖轮询层后可交付参考基线。普通回放的 `SamplingPlan` 独立管理抽样。


真实掉落结算同样把黑箱来源的产物投影为类似物品，与原表同名条目分卡统计、独立解锁与计数。终态账本按调用路径记录来源明确的存活签名。 [实机发现](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/cache/LootRuntimeObservationStore.java)

预算到期或执行中断时丢弃半抽，已有完整抽次仍可展示，未采样的环境层不参与包络。没有完整样本时沿用基础测量。隔离调用异常会熔断当前资源代的修改器，撤回内存和磁盘上的关联证据。待交付作业遇到已熔断的修改器时只发布基础测量。 [结果缓存与失效机制](#5-结果缓存与失效机制)

## 4. 调度与性能观测

`LootProbabilitySimulationWorker` 在服务端 tick 末尾按软预算推进规则捕获和结果提交。环境规划完成后先检查预算，区域编译可跨 tick 保留进度并复用代次级条件与函数解码缓存。条件试探在切片内分批采样，剩余试探先在下一切片续跑，再恢复区域编译。后台单线程根据已绑定规则计算概率。遇到栈级附魔回调时，后台按完整中间栈提交判定请求，由服务端后续切片解析候选与附魔能力。工作器取消作业时解除等待。轻量表可在当前 tick 内交付。

登录、重建与脏表同步登记待预热表 ID，新解锁与最近遇到的表优先。高优队列空闲时，工作器在温和的单 tick 预热预算内按低优队列水位连续恢复磁盘命中并补齐待算基准，达到预算或水位上限时礼让至下一 tick。

玩家打开表或切场景时，先按签发调用和规范场景绑定必要的工具有效等级，再查询内存或磁盘上的测量与试抽证据。工具附魔捕获未完成时仅在当前请求内计算。缺失的计算或试抽合并或提升到 `HIGH` 队列，已有测量可直接用于试抽结果的装配。目录重载取消过期任务，交付时检查代次令牌、生效资源和玩家进度。

列表投影可在后续规则无需读取该列表时略过不透明追加。略过后只补算能证明独立的目标，例如同表中未列入封闭新增候选的物品、可归属到其他来源的分组及已知子表入口。已存在的精确值和区间继续用于展示。目录候选仍来自规则和有来源证据的发现。 [列表投影](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/simulation/LootListProjection.java)

启动属性 `-Dusb.loot.profile=true` 将 `Constants.LOOT_PROFILE_ENABLED` 设为真，以 INFO 输出逐项完成、队列排空、规则求值与抽样耗时、缓存恢复、编码分段、场景投递与客户端时间轴。默认关闭时直接跳过性能采集及输出。`Loot cache summary` 汇总场景测量磁盘命中、其中的基准命中、黑箱试抽磁盘命中以及测量未命中与无指纹跳过次数，在预热和队列处理完毕、目录退役或停服时输出。

启动属性 `-Dusb.loot.trace=true`（或环境变量 `USB_LOOT_TRACE=true`）将 `Constants.LOOT_TRACE_ENABLED` 设为真，以 INFO 输出战利品捕获、结算、Lootr 与容器暂存、实机观测记录与投递、进度编码与出站发送及客户端提交链路，并通过单次抽取分配的 `trace` 与延迟宿主标识 `pending` / `inventory` 串联全链；该开关与性能剖析开关正交，默认关闭时零运行时分配。

生产 INFO 保留低频生命周期事件，包括目录发布完成（`Server catalog published`）、显式重建、数据迁移及非空实机观测恢复；`Prepared loot catalog` 与进度重同步走 DEBUG。黑箱试抽常规诊断、实机观测结构/上下文跳过与观测桶或样本上限提示按目录代次或会话去重走 DEBUG。未知条件按目录代次和条件类型发出汇总 WARN（完整表清单走 DEBUG），规则捕获达到告警门槛按 `(代次, 表, 环境)` 去重告警，账本截断按 `(代次, 表, 限制)` 去重告警，Lootr 容器兼容缺失按 `(代次, 表, 容器类型)` 去重告警，个人同步事务编码超限在服务端记录带上下文的 WARN 并向客户端发送空失败帧。模组日志统一经 `Constants.LOG` 与 `Constants.LOG_TAG` 输出，采用空格分隔的 `key=value` 字段约定。 [捕获诊断](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/simulation/LootProbabilitySimulationJob.java)

求值详情记录单池权重预算与全局求值预算的耗尽次数，并记录实际构建的总权重状态峰值和该步权重跨度。结合目录构建诊断可以区分路径投影的开销与权重递推的开销。

完成日志的 `elapsed_ms` 从任务首次推进计至最终交付，涵盖跨 tick 等待和后台求值。`server_active_ms` 和 `server_cpu_ms` 统计服务端线程的推进切片。`capture_us` 汇总规则准备的墙钟时间，其中 `plan_us` 记录环境规划及准备初始化，`compile_us` 汇总区域编译和条件试探。`publish_us` 记录最终提交和交付。

## 5. 结果缓存与失效机制

| 证据 | 查找键 | 生命周期 |
|---|---|---|
| **场景测量** | 内存绑定调用地址、规范场景及有效附魔事实。磁盘指纹还绑定生效规则、目录签名、相关物品的变体声明、上下文、特性旗标和熔炼结果 | 稳定结果在内存中优先保留共享基准。动态工具等级可按当前有效等级匹配旧测值。中间栈附魔能力仍在服务端线程查询，不阻断磁盘指纹；工具附魔捕获未完成的请求跳过磁盘指纹 |
| **发现边** | [DiscoveredLootEdges](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/cache/DiscoveredLootEdges.java) 校验宿主、查询表、子表的生效内容摘要与活跃不透明修改器的 Codec 摘要 | 缺少稳定摘要时仅在本代使用。来源、透传判定和环状态独立于玩家进度及实机见证 |
| **黑箱试抽** | 绑定回放地址、统计目标、目标维度、工具有效附魔等级及生效修改器链。表摘要覆盖主表及求值图可达的原生子表和可解析注入表 | 常规场景达到抽数上限、tick 上限或早筛结束时，有完整抽次即可写盘。实时定位和发现新调用的批次仅当代复用。工具附魔捕获未完成的证据限当前请求。预览、中断和零抽次跳过缓存 |
| **实机观测** | 表入口、宿主角色、实体存在性、工具栈与量化幸运值 | 以独立存档文件保存，按表的规则结构指纹校验 |

`LootCacheStorage` 按需加载各桶，启动时自动清理历史遗留的 `l1/`、`l2/` 与 `manifest.dat`，定期分批刷盘并在停服时提交剩余写入。分片读盘校验外层协议与指纹后保留原始字节，在指纹命中或熔断失效核对时按需解码并剔除损坏载荷。坏桶或不匹配格式按空缓存加载。基线条目在满桶淘汰时享有有限的保鲜加权窗口，避免过期旧版基线挤压活跃场景。纯不透明回退修改器的外层条件依赖可完整捕获时，其参考基线可持久化。存在未捕获动态状态、异常或未收敛试探、求值缺口或不可复现异常的测量按当前输入重求。磁盘路径及格式见[本地持久化与数据迁移](../foundation/persistence.md#1-版本轴与事实源)。 [测量指纹](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/cache/MeasurementFingerprint.java) · [试抽指纹](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/cache/BlackboxProbeFingerprint.java) · [ADR-0011](../../adr/0011-minimal-semantic-cache-keys.md)

场景测量和黑箱试抽共用生效表与条件的规范编码，保留候选权重、数量、触发条件和子表调用关系。场景测量按目录签名区分物品，只有变体声明指定的组件参与物品身份。工具、附魔和幸运值来自规范场景，`apply_bonus` 另取实际生效的附魔等级。语义版本进入测量键，旧键失配时按当前输入重求。

黑箱按物品注册名合并统计目标，类似注入另分来源。规则候选只取物品注册名和数量，不读取实例组件。修改器按执行顺序写入 ID、归属模组、规则来源、语义版本和动态依赖。不透明回退规则另取 Codec 摘要，NeoForge 在其语义版本中记录模组版本。原表、子表与已建模修改器在编译时记录工具、幸运和群系依赖，隔离调用补充运行时读取。分片按表索引合并后的读集，查盘时只投影对应的场景参数。

每批试抽共享环境层与完整抽次，各目标记录确认命中、可能命中和数量。类似物品在终表中观测到实际附魔时，随证据保存「已附魔」提示标记，物品签名和缓存键保持不变。打开页面与拉取选中场景时分别查找基础测量和黑箱证据。仅黑箱命中时，工作器补算基础测量，再叠加已有试抽结果。

### 启动、重载与失败保护

真实抽取可将已注册表交给当前资源分析预热。服务端 tick 按表推进，共享单表编译的成功与失败缓存。分析对象随资源或规则更新替换，目录收录由配置根和可达调用确定。

- **目录发布与点开加速**。在启动事件分发结束后的服务端 tick 构建目录并发布索引摘要。打开调用时按当代签发选项恢复已保存选择。所需证据齐备时单播 `ScenarioMeasurementDelta`。
- **数据包重载和事件驱动配置刷新**。配置管理器在服务端观察资源代次变化；NeoForge 通过全已加载模组 Mod Event Bus 监听 `ModConfigEvent.Loading` 与 `ModConfigEvent.Reloading` 推进配置修订号，并在服务端按需核对已观测配置与 `DynamicStateToken`，仅当影响已发布目录的输入实际变化时签发新目录代次。
- **作业完成**。最终提交验证当代资源、目录令牌与规范场景。工作器可交付一次预览，终态一起提交正式证据。目录重建清空派生缓存的时机见[目录维护命令](journal-catalog-build.md#3-调试命令与目录稳定性)。
- **实机观测加载与失效**。世界启动时读取实机观测文件，条目按表记录当时的规则结构指纹；当前指纹与记录不符的条目在核对时清除并记录表标识，其余条目立即参与测量组装与展示。进程内按固定周期限量刷盘，停服时不留待写。
- **基准失败**。异常维持「未知」证据，自动基准按代次记忆失败。新的目录代次可重新受理基准，玩家可显式再次请求模拟。

## 6. 约束目录与按需请求链路

`SimulationConstraintCatalog` 按完整输入校验模拟、缓存和辅助请求。单次求值内对等价的递归表调用复用内存备忘。默认工具复用分类 `default_tool`，缺省为空手。工具来自子树的 `match_tool`，标签取代表成员并保留谓词说明。当前附魔真值由有效参数和工具的默认组件共同决定。 [约束目录](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/simulation/SimulationConstraintCatalog.java)

场景测量回包携带 `ScenarioMeasurementDelta.excludedEntries` 表级隔离标记。载荷路由与正文预算见[网络与同步](../foundation/network.md#3-同步模式与线路契约)。

```mermaid
sequenceDiagram
    actor C as 客户端
    participant S as 服务端主线程
    participant W as Worker
    participant D as 场景测量与黑箱试抽磁盘区

    C->>S: RequestScenarioSimulationPayload(requestId, ScenarioSelection)
    S->>S: 核对代次令牌、签发域和请求额度
    alt 过期、越界或限流
        S-->>C: 拒绝(requestId, 原内容上下文, currentGeneration, 原因)
    else 所需证据已齐备
        S->>D: 当代内存未命中时按需读取对应分区
        S-->>C: 结果(requestId, simulation=true, 测值身份, DTO)
    else 入队或加入同输入工作
        S->>W: 保存该玩家最新票据，按 tick 分片执行
        W->>S: 完成求值及所需试抽，提交等待票据
        S->>D: 分区登记符合准入条件的终态证据
        S-->>C: 按个人票据单播结果或过期终态
    end
```

- **共享工作与个人票据**。同代的同一调用及完整规范场景输入共享一项工作。玩家重试时替换票据，额度按玩家与该工作的等待关系计一次。完成只消费一次提交权，释放等待额度。基准工作可同时接收玩家等待者，基准发布与个人单播各按其归属交付。
- **结果缓存与交互终态**：客户端按内容身份验证测值，再写入对应输入缓存；晚到的有效旧输入可供以后切换查看，当前选择保持原值。模拟回执仅结束同 requestId 的 pending，缓存拉取保留独立种类。拒绝先匹配原票据，再触发所需目录刷新。完整字段与线程边界见[网络与同步](../foundation/network.md#31-通用协议原则)。
- **推荐通道**：`SimulationAssistHandler` 校验同代内容和签发目标后调用范围内求解，独立冷却、超时与预览由辅助交互管理；应用推荐使用原草稿版本，显式计算另行触发。客户端动作、快照和版本草稿见[笔记 GUI 内部机制](journal-ui-internals.md#4-场景条件页与文档动作)。

## 7. 相关文档

- [战利品表系统](../subsystems/loottable.md)
- [战利品表函数与展示规则](loottable-functions-and-display.md)
- [笔记目录构建细节](journal-catalog-build.md)
- [网络与同步](../foundation/network.md)
- [本地持久化与数据迁移](../foundation/persistence.md)
