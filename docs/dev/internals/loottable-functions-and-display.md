# 战利品表函数与展示规则

> 本文档说明战利品表子系统中的概率呈现、条件与函数说明，以及开发调试表的接入。
> 本文件不参与主任务导航，由[战利品表系统](../subsystems/loottable.md)与[战利品表机制细节](loottable-mechanics.md)按需链接。

## 1. 展示值派生与条件渲染规则

### 1.1 当前场景的概率

目录按有效场景输入索引求值证据。物品和来源合集分别观察一次完整抽取的最终列表中是否至少保留一件对应产物。子表入口观察父表抽取中该直接子表是否产出，打开子表后使用子表自身的有效输入。子表入口尚不可读时，已知产物路径留在父表，网格与场景使用对应的父表物品目标。子表解锁后刷新受影响的调用描述和测值。

`JournalProbability` 统一卡片、Tooltip 和排序。精确值显示百分比，可证零显示 `0%`。「全部 / 自选」对当前地点条件限定的可达域取逐事件的上下界，未勾选地点时使用完整地点域。区间保留端点及其依据，只有展示时向外舍入。场景缺少确定性事实时，按事件显示条件提示、区间、未知或适用的参考值。可执行的抽样估计标记为 `≈`，零次命中显示「未命中」，抽样次数和内部诊断在 `F3+H` 查看。

参考值在卡片上加星标，并按显示的数值参与排序。当前场景缺少最终数值时，可显示略过无法量化的修改器路径后求得的参考值。若已有最终结果区间，参考值须使该区间收窄，Tooltip 同时保留计入全部生效规则的范围。规则 ID 与求值阶段可在 `F3+H` 查看。独占于停用来源的条目保留排除态，发现状态决定物品和子表名称是否可见。 [文本格式规范](../foundation/text-format.md)

### 1.2 条件保真度、函数树与信息分层呈现

- **玩家层与诊断层分流**：
  - **玩家层（默认 UI）**：展示本地化名称（物品、附魔、药水、群系、结构、方块、流体、属性、山羊角与常用标签）、自然语言时段/方位/逻辑连接词、紧邻概率的前置掉落数量摘要、单行参考概率说明与幸运方向趋势；未识别的第三方自定义条件优先展示所属模组友好提示；恒真（`100%`）模组配置开关仅参与服务端求值与缓存指纹、在展示层隐藏，`< 100%` 的有效配置概率在物品 Tooltip 条件区保留；超长群系/结构等列表条件在行内折叠为代表项与总数并在 Tooltip 自动折行展开完整列表；场景页分支区聚焦有环境/工具/附魔/幸运门槛、未解析条件或已观测额外掉落的条目并按展示语义合并同源分支，外部模组规则按模组命名空间聚合影响与模组名称后统一收拢进「模组联动」分区；考古页顶栏收敛为左右两栏，计算就绪且存在外部模组规则介入时右侧按钮以简洁玩家文案直达场景页「模组联动」分区；GLM 底层上下文参数细节写入服务端 `DEBUG` 日志，底层技术函数（如 `set_custom_model_data`、`toggle_tooltips`、`set_components`、`set_custom_data`、`copy_custom_data`）在无独立条件时默认省略；
  - **高级提示层（`F3+H`）**：展示表 ID、标签 ID、抽样计数明细、修改器和自定义/未读到条件注册名、求值原因、底层技术函数与推荐路径见证。
- **保真度三态（`analysis_fidelity`）**：服务端解析层在描述不完整时标记 `partial`，无解析器或编码/绑定失败时标记 `unreadable`（玩家层展示友好提示，原始条件注册名在 `F3+H` 下展示）。客户端根据标记自动使用斜体或 `CONDITION_UNREADABLE` 语义色（见[文本格式规范](../foundation/text-format.md)），不自行推断条件语义，也绝不把动态概率伪装成 `100%`。
- **函数与途径在 Tooltip 及灯箱中的渲染规则**：
  - `ModLootConditions` 对默认上下文与当前战利品实体的 `LootWorldCondition` 直接透传内部谓词文案（坐标取整细节记入元数据），`ProbabilityFormat.flattenGenericWrappers` 统一穿透 `location_check`、`weather_check` 与 `world_source.*` 通用包装容器；
  - 客户端 `AcquisitionPathSimplifier` 在不改变服务端路径语义的前提下，对多条获取途径执行精确等价去重、单一位置集合（维度 / 群系 / 结构）同构归并，并将跨途径共有条件、共有来源与共有效果提取至顶部「共同条件」芯片区，各途径仅列差异项；
  - 服务端沿完整函数链计算每条路径的数量范围并随目录下发。客户端读取范围，说明树的裁剪只影响规则展示。
  - Tooltip 中较长生物群系/结构列表自动折叠为代表项与总数，并经 `JournalRichTooltip` 两阶段宽度自适应与高度预算防截断兜底；完整群系列表与全部途径可在宽屏「物品获取详情」灯箱中无折叠查阅；
  - 全部途径均无条件和有效效果时隐藏规则区；复杂多途径或较长规则树复用 `TooltipBuilder` 的 Shift 展开提示；完整展开且无自身条件的 `sequence` / `reference` 省略包装层，连续相同兄弟函数自动折叠为「同上 ×N」，递归深度上限 `8`；
  - 附魔与标签名称在客户端通过带注册名回退的 `Component` 本地化；概率与条件继续沿用双介质语义色规范。

## 2. 函数静态描述与策略登记

精确求值在隔离物品栈上按顺序应用函数。随机附魔按候选及等级的均匀质量求值，缺省 `options` 使用附魔注册表，显式 `options` 使用声明的候选。等级附魔将候选费用范围取并集，从 NumberProvider、两次整数附加及两次浮点扰动的离散分布计算是否附上任意附魔。普通书在等级附魔路径上始终转换为附魔书，是否带附魔仍由费用命中决定。耐久和炖菜按实际数值分布求有限产物。 [求值算法](loottable-mechanics.md#31-概率求值引擎-lootprobabilitysimulator)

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
