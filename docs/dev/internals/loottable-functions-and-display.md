# 战利品表函数与展示规则

> 本文档说明战利品表子系统中的概率呈现、条件与函数说明，以及开发调试表的接入。
> 本文件不参与主任务导航，由[战利品表系统](../subsystems/loottable.md)与[战利品表机制细节](loottable-mechanics.md)按需链接。

## 1. 展示值派生与条件渲染规则

### 1.1 当前场景的概率

目录按有效场景输入索引求值证据。物品和来源合集分别观察一次完整抽取的最终列表中是否至少保留一件对应产物。子表入口观察父表抽取中该直接子表是否产出，打开子表后使用子表自身的有效输入。子表入口尚不可读时，已知产物路径留在父表，网格与场景使用对应的父表物品目标。子表解锁后刷新受影响的调用描述和测值。

`JournalProbability` 统一卡片、Tooltip 和排序。具体场景按已绑定事实求值，精确值显示单点百分比，可证零显示 `0%`。汇总口径对可达环境取逐事件的上下界，展示区间时向外舍入。条件估算与整表抽样均以 `≈` 标记估算值，以「抽取未命中」显示抽样零命中且不记录概率。普通提示解释抽样结果，开启高级提示后可查看抽取次数与命中次数。

目录按结果签名合并原表与可解析的注入产物，物品详情保留各自的获取途径和来源。黑箱注入按注册名和注入模组生成独立的「类似物品」。来源明确时，同一来源的组件变体归入同一条目。普通签名的近似附魔只影响该注册名下的普通签名。物品级列表测试按注册名求联合事件，同抽只计一次。

已有解析结论的目标沿用原读数。透传子表可补齐稀有候选，其他目标按完整终表显示估算值或来源歧义区间。各层均未命中时优先保留参考基线，预先可知但依赖抽样评估的候选在抽样未命中时标注「抽取未命中」且不记录概率。真实掉落仅为无法预先得知、黑盒试抽未命中且实机发现的类似物品及来源组补上「实机发现」，同样不记录概率。只有真实掉落参与收集进度。停用来源显式携带排除归属并显示「未计入」，优先级高于实机见证。目标维度缺少可用的已加载区块时，联动提示说明本次仅展示参考基线。 [文本格式规范](../foundation/text-format.md)

参考基线在卡片上以紧凑星标后缀呈现，精确基线显示 `75%*`，估算基线叠加估算标记显示 `≈25%*`，统一使用基线语义色。模组按钮显示来源摘要，场景页展示具体来源、影响与操作。物品提示保留适用的参考原因。 [提示键](../../../common/src/main/resources/assets/unsuspiciousblock/lang/en_us.json)

同一宿主表内来自同一其他模组的独立注入条目仅含 1 个时平铺展示，达到 2 个及以上时折叠为来源分组卡片。分组卡片显示同次抽取中至少命中一件该来源产物的联合概率，形态覆盖精确、估算、抽样与估算基线；成员边际概率不参与求和。 [来源分组](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/catalog/CatalogProjection.java)

### 1.2 条件保真度、函数树与信息分层呈现

- `JournalProbability.ChanceReading` 区分调用口径与全部变体汇总。`Probability.primaryReading()` 为排序、覆盖提示和参考来源汇总提供主证据，`JournalProbability.itemReadings` 按主次组织提示与详情，保留当前变体和任意变体的不同证据。子表入口显示父表一次抽取中子表至少产出一件物品的机会，进入子表后按子表内掉率展示。单值百分比只在等于 1 时显示 `100%`，近 1 的进位值显示 `>99.9%`，极小的非零值显示 `<0.01%`。区间端点按上下界向外舍入。
- 场景页、Tooltip 和灯箱使用本地化名称、自然语言时段与逻辑连接词。概率旁显示数量摘要和幸运趋势，联动按模组汇总。过长的群系或结构列表在行内显示代表项与总数，Tooltip 展开完整列表。`F3+H` 可查看表和标签 ID、可读联动规则的标识、底层技术函数与推荐路径见证。
- 条件展示消费服务端的 `analysis_fidelity` 标记。可读条件保留描述和逻辑结构。含不可读子项的 AND 展示其余可独立成立的必要条件，含不可读子项的 OR 或 NOT 整体省略。场景页和灯箱以可见条件生成展示行，隐藏条件的分支保留中性状态。完整条件树仍参与服务端求值。
- **函数与途径在 Tooltip 及灯箱中的渲染规则**：
  - `ModLootConditions` 对默认上下文与当前战利品实体的 `LootWorldCondition` 直接透传内部谓词文案（坐标取整细节记入元数据），`ProbabilityFormat.flattenGenericWrappers` 统一穿透 `location_check`、`weather_check` 与 `world_source.*` 通用包装容器；
  - 客户端 `AcquisitionPathSimplifier` 在不改变服务端路径语义的前提下，对多条获取途径执行精确等价去重、单一位置集合（维度 / 群系 / 结构）同构归并，并将跨途径共有条件、共有来源与共有效果提取至顶部「共同条件」芯片区，各途径仅列差异项；
  - 服务端沿完整函数链计算每条路径的数量范围并随目录下发。客户端读取范围，说明树的裁剪只影响规则展示。`QuantityReading` 合并同一路径内与终值范围一致的唯一无条件数量赋值。累加、条件赋值和不同口径的数量各自保留。
  - Tooltip 中较长生物群系/结构列表自动折叠为代表项与总数，并经 `JournalRichTooltip` 两阶段宽度自适应与高度预算防截断兜底；完整群系列表与全部途径可在宽屏「物品获取详情」灯箱中无折叠查阅；
  - 全部途径均无条件和有效效果时隐藏规则区；复杂多途径或较长规则树复用 `TooltipBuilder` 的 Shift 展开提示；完整展开且无自身条件的 `sequence` / `reference` 省略包装层，连续相同兄弟函数自动折叠为「同上 ×N」，递归深度上限 `8`；
  - 附魔与标签名称在客户端通过带注册名回退的 `Component` 本地化；概率与条件继续沿用双介质语义色规范。

## 2. 函数静态描述与策略登记

精确求值在隔离物品栈上按顺序应用函数。随机附魔按候选及等级的均匀质量求值，缺省 `options` 使用附魔注册表，显式 `options` 使用声明的候选。NeoForge 提供栈级可施加性、主物品和附魔能力，Fabric 在原生筛选点使用 `ACCEPTABLE` 与 `PRIMARY`。判定前保留栈组件及数量。已知输入交给服务端扩展点处理，未确定的中间栈在相关结果上保留不确定证据。等级附魔将候选费用范围取并集，从 NumberProvider、两次整数附加及两次浮点扰动的离散分布计算是否附上任意附魔。普通书在等级附魔路径上始终转换为附魔书，是否带附魔仍由费用命中决定。耐久和炖菜按实际数值分布求有限产物。 [求值算法](loottable-mechanics.md#31-概率求值引擎-lootprobabilitysimulator)

### 2.1 预览上下文与身份保真

静态投影期间安装 `LootFunctionPreviewContext`，从当前服务器读取 `ITEM_MODIFIER` 与熔炼配方（不构建 `LootContext`、不执行随机掉落）：

- **节点与嵌套预算**：包装预览与内层描述分别限制为 `8` 层、单次内层展开 `128` 个节点；超限写入 `analysis_incomplete` / `truncated`，确保不把缺失条件误判为无条件。
- **熔炼**：预览读取原生配方查询，求值按同一顺序冻结配方产物。原料匹配等同于物品列表时，按输入物品定位首个匹配。未知匹配只影响可能在首个已知匹配前命中的输入。预览、路径数量和求值均采用当前 Loader 的产量规则。
- **容器内容隔离**：`set_contents` / `modify_contents` 摘要最多列出 `8` 项、`8` 层、共享 `32` 个条目节点预算；容器内物品不并入外层物品目录或完成度进度。
- **数量与身份分离**：掉落条件与纯粹修改数量的函数不降低结果签名精度；历史 `APPROX_ITEM_ONLY(function)` 进度在同物品当前签名唯一时自动迁移，存在歧义时保留原记录。

### 2.2 能力登记与线格式策略 (`semantics_v1`)

[`LootFunctionHandlers`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/analysis/LootFunctionHandlers.java) 为每类原版或自定义函数登记必需的 `LootFunctionDescription` 与可选的 `LootFunctionPreview`（返回 `Applied`、`NeedsContext` 或 `Unsupported`）：

- **类型化策略 (`FunctionSemantics`)**：描述函数的效果类别（`FunctionEffectKind`）、保真度、随机性、预览不确定性与身份影响；包装器聚合子策略。
- **空操作证明 (`displayNoOp`)**：非书类物品上的空附魔映射在证明未修改身份且无附魔效果后标记为 `displayNoOp` 并省略展示；普通书因可能转化为附魔书，不作空操作省略。
- **线格式元数据编码 (`semantics_v1`)**：写入 `CatalogStreamCodec` 时每个节点最多保留 `32` 项元数据（优先保留策略、语义不完整、裁剪与空操作标记，辅助键按字母排序，键与值分别截断在 `64` / `512` 字符内）。

## 3. 开发模式调试表 (`LootDebugMode`)

[`LootDebugMode`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/diagnostics/LootDebugMode.java) 是进程级开关（系统属性 `usb.loot.debug` 优先于环境变量 `USB_LOOT_DEBUG`）：

- **关闭时（默认）**：`ArchaeologyJournalCatalog` 与 `JournalCategoryLoader` 跳过 `archaeology/debug/` 前缀战利品表与 `journal_categories/dev_debug.json`，普通玩家目录完全不可见。
- **开启时（`-Dusb.loot.debug=true` 或 `USB_LOOT_DEBUG=true`）**：调试表与调试分类进入目录，用于核对函数包装嵌套、天气/时间场景、>64 函数裁剪及解析深度超限等边界样本（资源位于 `data/unsuspiciousblock/{loot_table/archaeology/debug/,journal_categories/dev_debug.json,item_modifier/debug_*.json}`）。

## 4. 相关文档

- [战利品表系统](../subsystems/loottable.md)
- [战利品表机制细节](loottable-mechanics.md)
- [文本格式规范](../foundation/text-format.md)
- [Mixin 边界与接线](../foundation/mixin.md)
