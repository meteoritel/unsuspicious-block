# 方块与物品

> `core/block/`、`core/blockentity/`、`core/item/`、`core/specimen/`、`core/pottery/`、`core/recipe/` 与 `core/inventory/` 包的架构：不可疑方块封存、制陶工作站、可疑解析仪与考古铲、标本箱便携代理、回溯粉、咕噜荆芥与自定义配方。
> 本文件是上述内容的权威入口。通用清单注册模式见[注册架构](../foundation/registration.md)；淘盘变体与淘洗点系统见[淘洗系统](panning.md)；结构回溯的随机重放细节见[方块与物品机制细节](../internals/blocks-items-details.md)。

## 1. 代码地图

**方块与方块实体**

| 内容 | 类位置 | 角色 |
|---|---|---|
| 不可疑的沙子 / 沙砾 | `core/block/UnsuspiciousBlock` + `core/blockentity/UnsuspiciousBlockEntity` | 可放置的伪装可疑方块，封存玩家放入的物品，具重力与碎裂掉落 |
| 纹饰陶轮台 | `core/block/PotteryWheelBlock` + `core/blockentity/PotteryWheelBlockEntity` + `core/pottery/PotteryWheelMenu` | 制陶工作站，支持漏斗自动化 |
| 未烧制陶罐 | `core/block/UnfiredDecoratedPotBlock` + `core/blockentity/UnfiredDecoratedPotBlockEntity` | 在热源上方烧制，按原朝向与四面纹饰成型 |
| 咕噜荆芥 | `core/block/PurrmintCropBlock`、`PurrmintBlock`、`PottedPurrmintBlock` | 耕地幼苗、独立成熟植株及沿用原版花盆交互的光环盆栽 |
| 扫描与容器状态注入 | `ScanStateHost`、`BrushableBlockEntityScanState`、`TrackedContainerLootState`、`ContainerLootTracking`、`DecoratedPotLootState` | 注入原版方块实体与容器的鸭子接口及持久状态（见[Mixin 边界与接线](../foundation/mixin.md)） |

**物品**（统一登记在 `core/item/ModItems.REGISTRY_MANIFEST`）

| 物品 | 类位置 | 角色 |
|---|---|---|
| 可疑解析仪 | `core/item/SuspiciousReaderItem` | 扫描单方块/范围战利品与容器高亮，含能量系统 |
| 考古铲 | `core/item/ArchaeologicalShovelItem` | 直接取出已扫描战利品、向下连挖与潜行防误挖保护 |
| 淘盘（铜/金/黑曜石） | `core/item/PanItem` + `core/item/PanProfile` | 长按淘洗（详见[淘洗系统](panning.md)） |
| 考古笔记 | `core/item/ArchaeologyJournalItem` | 打开笔记 GUI 的无状态入口（含按键提示） |
| 猫之瞳 | `core/item/EyeOfCatItem` | 驱动附魔台候选揭示与铁砧/砂轮分解预览 |
| 猫之手 | `core/item/HandOfCatItem` | 绑定玩家 UUID 的猫族信物（详见[猫族关系系统](cat-favor.md)） |
| 标本箱 | `core/item/SpecimenBoxItem` | 5 格便携容器，代理箱内随身物品、图腾与饰品效果 |
| 回溯粉 | `core/item/RewindDustItem` | 在原位置重新放置世界生成结构 |
| 古代金币 / 失落书页 / 基页 / 花火粉 | `ModItems` 工厂返回 `Item` 或 `DescribedItem` | 货币、合成材料与燃料（`DescribedItem` 统一按 `TooltipBuilder` 规范输出并支持安全折行） |
| 咕噜荆芥花枝 | `core/item/PurrmintSprigItem`、`core/effect/HissingEffect` | 采剪产物，作为原版迷之炖菜的花材提供一次哈气反击 |
| 半截胡萝卜（带缨 / 尖尖）/ 勉强粘好的胡萝卜 | `core/item/HalfCarrotItem`、`core/item/BarelyGluedCarrotItem` | 雨天胡萝卜彩蛋掉落与蜂蜜粘合奖励食物（默认隐藏于创造模式物品栏） |

**数据资源与平台差异**

- **数据资源**：配方位于 `data/unsuspiciousblock/recipe/*.json`；模型、方块状态与语言文件位于 `assets/unsuspiciousblock/`。
- **网络与客户端**：扫描结果同步使用 `SyncReaderScanResultPayload`（见[网络与同步](../foundation/network.md)）；GUI、HUD 与模型渲染位于 `client/`（见[客户端与 GUI](client-ui.md)）。
- **平台差异**：花火粉燃料时间（Fabric `FuelRegistry` vs NeoForge `FurnaceFuelBurnTimeEvent`）；咕噜荆芥花枝堆肥（Fabric `CompostingChanceRegistry` vs NeoForge `neoforge:compostables` 数据映射）；标本箱不死图腾代理（Fabric `ServerLivingEntityEvents.ALLOW_DEATH` vs NeoForge `LivingDeathEvent`）；雨天胡萝卜彩蛋掉落替换（Fabric `BlockDropResourcesMixin` vs NeoForge `BlockDropsEvent`）。

## 2. 核心数据流

### 2.1 不可疑方块封存（合成 → 放置 → 取出）

```mermaid
flowchart LR
    Craft["合成：UnsuspiciousSealingRecipe / UnsuspiciousCreationRecipe"] --> Seal["SealedContents.seal(carrier, item) — 写入 CONTAINER 组件并记录合成者"]
    Seal --> Place["放置：UnsuspiciousBlock.setPlacedBy — 从 CONTAINER 读取至 UnsuspiciousBlockEntity"]
    Place --> Remove["刷拭或破坏：UnsuspiciousBlock.onRemove — popResource 弹出封存物品"]
```

### 2.2 解析仪扫描与笔记追踪

```mermaid
flowchart LR
    Use["SuspiciousReaderItem.useOn (0 级单方块 / 1-3 级范围)"] --> Scan["scanBrushable 解析战利品与绑定宿主"]
    Scan --> Track["LootTrackingContext + LootTrackingEvents.submit (Deferred 策略：先暂存待定日志，物品实际取出后转正)"]
```

### 2.3 便携容器携带检测

```mermaid
flowchart LR
    Query["玩法 / 按键 / Tooltip 查询"] --> Carried["CarriedItems.isPresent / containsMatching / mutateFirst"]
    Carried --> Scope["同步扫描：原版背包 + 饰品栏 + PortableContainer 第一层"]
    Scope --> Write["若修改箱内物品，由容器实现写回父物品"]
```

## 3. 关键类

| 类 | 职责 |
|---|---|
| `UnsuspiciousBlock` | 不可疑的沙子与沙砾共用实现，继承 `FallingBlock` + `EntityBlock` |
| `SealedContents` / `SealedContentsDisplay` | 封存物品与合成者读写（`seal` / `getSealedItem` / `recordCrafter`）；物品 Tooltip 与 Jade 共用的封存展示行 |
| `UnsuspiciousBlockInteractions` | 不可疑方块上的交互收敛点 |
| `SuspiciousReaderItem` | 能量管理、扫描等级、范围扫描与主副手协作 |
| `ArchaeologicalShovelItem` | 已扫描取物、向下连挖与沙砾掘金 |
| `PanItem` / `PanProfile` | 淘盘共同基类与三把盘的能力数据 |
| `SpecimenBoxItem` / `SpecimenBoxContents` / `SpecimenBoxMenu` / `SpecimenBoxTooltip` / `SpecimenBoxTotemProxy` | 标本箱本体、读写封装、5 格菜单、悬浮预览与图腾死亡代理 |
| `RewindDustItem` / `StructureRewindService` / `StructureRewindCooldownData` | 结构回溯入口、逐区块调度服务与维度冷却账本 |
| `PortableContainer` / `CarriedItems` | 便携容器第一层内容暴露接口与全携带范围查询入口 |
| `ModRecipeSerializers` | 自定义配方序列化器注册清单 |

## 4. 不可疑方块与制陶系统

### 4.1 不可疑方块与封存

[`UnsuspiciousBlock`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/block/UnsuspiciousBlock.java) 复制原版可疑沙子/沙砾的方块属性（`ofFullCopy`）与下落碎裂物理：

- **重力与数据保留**：`tick` 检测到下方为空时按沙子逻辑掉落；`setPlacedBy` 将物品 `CONTAINER` 组件同步到 `UnsuspiciousBlockEntity`，`onRemove` 弹出封存物品。
- **合成者记录**：`SealedContents.recordCrafter` 保存 `CrafterIdentity{uuid, name}`，用于解析仪展示“由谁封存”。

### 4.2 纹饰陶轮台与半成品

- **纹饰陶轮台**：`PotteryWheelBlock` 与 `PotteryWheelBlockEntity` 实现制陶工作站及漏斗自动化，由 `PotteryWheelMenu` / `PotteryWheelScreen` 提供界面与预览。服务端复用同一加工判定确定产物和材料成本，输入或资源代次变化时重算。材料齐备时，菜单预览实际产物。`PotteryWheelRenderer` 根据方块状态渲染转盘、湿黏土和槽内水面。水瓶槽持有原版水瓶时，凹槽内显示使用原版静水动画与群系水色的水面。
- **未烧制陶罐与陶片**均通过 `POT_DECORATIONS` 保存纹饰。陶罐的各面独立，陶片压印时由 `UnfiredDecoratedSherdItem` 将同一纹饰写入四面。两种坯件的烧制入口见[配方与熔炼](#10-配方与熔炼)。

## 5. 可疑解析仪与考古铲

### 5.1 可疑解析仪 (`SuspiciousReaderItem`)

能量与扫描等级存储在物品 `CUSTOM_DATA` 组件中（`MAX_ENERGY = 512`、`ENERGY_PER_COIN = 256`、`MAX_SCAN_LEVEL = 3`）：

- **扫描模式（`V` 键切换）**：`0` 级免费单方块查看内容；`1–3` 级以点击面反向偏移 `scanLevel` 格为中心扫描 `(2*level+1)^3` 立方体并高亮战利品容器，消耗 `等级数 + 新扫描可疑方块数` 点能量（已扫描过的不重复计费）。
- **充能与浪费保护**：耐久条按绿/黄/红显示电量，范围扫描能量不足时自动消耗背包古代金币充能（`tryRecharge`）；潜行右键空气手动充能时，若已损能量不足 `256`，先提示可能浪费并在 `20` tick 窗口内再次操作才强制确认。
- **客户端外观**：`ModClientLifecycle` 注册的物品属性根据物品栈选取模型。缺省能量按满能量处理，零能量优先显示熄灯的静态贴图。有能量时，单方块模式亮灯并收起扫描棒，范围模式使用各扫描等级对应的贴图帧间隔。
- **主副手让位**：主手解析仪、副手考古铲面对**已扫描**的可疑方块时，`useOn` 开头识别并让位给副手取物（原版可疑方块客户端返回 `PASS` 触发副手；外部可疑方块由服务端权威直接委派副手执行）。
- **扫描宿主与追踪接线**：`SuspiciousBlockTargets` 统一调度原版可疑方块、不可疑封存方块与外部可疑方块适配器。原版与封存方块通过 `ScanStateHost` / `BrushableBlockEntityScanState` 与 `BlockEntitySync` 维护状态；Lootr 可疑方块由 `LootrBrushableCompat` 经公开 API 与外置存储按每玩家维护扫描授权与结算。 [追踪数据流](../internals/journal-tracking.md)

### 5.2 考古铲 (`ArchaeologicalShovelItem`)

- **直接取物与防误挖保护**：右键已由自己扫描的可疑方块立即取出战利品；普通左键挖掘可疑方块仅显示裂纹而无法破坏、也不触发连挖，**必须按住 Shift 潜行**才能单格破坏。
- **向下连挖与掘金**：非潜行挖掘沙子/红沙/砂砾等铲类方块时向下连挖最多 `3` 格，自动避开可疑方块及其下方支撑方块；挖掘沙子/红沙/砂砾有 `0.3%` 概率额外掉落古代金币。

## 6. 淘盘、标本箱与便携容器

- **淘盘 (`PanItem` + `PanProfile`)**：铜、金、黑曜石三把盘共享基类，差异全部由 `PanProfile` 声明（耐久、铁砧材料、可采变体集合、幸运加成与再生概率），通过能力交集判定保证不支持的组合直接让位原版；详情见[淘洗系统](panning.md)。
- **标本箱与 `CarriedItems`**：[`SpecimenBoxItem`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/item/SpecimenBoxItem.java) 为 `5` 格便携容器（`CONTAINER` 组件持有箱内物品，`SpecimenBoxTooltip` 提供悬停预览）。放于背包、饰品栏时，箱内**第一层**可随身生效物品（如考古笔记、猫之瞳、猫之手绑定、兼容 Artifacts 饰品）经 `CarriedItems` 纳入个人携带范围；箱内不死图腾经 `SpecimenBoxTotemProxy` 代理原版死亡保护。服务端菜单绑定实际打开的物品栈并同步载体槽，每次交互从当前内容开始，和随身物品、图腾及饰品 adapter 共用 `SpecimenBoxContents` 的提交规则（详情见[方块与物品机制细节](../internals/blocks-items-details.md)）。

## 7. 结构回溯 (`RewindDustItem`)

对世界生成结构的任意部件包围盒内方块右键，消费一份回溯粉（创造模式不消耗），由 `StructureRewindService` 在服务端逐区块（每 tick 一区块）重新放置整个结构（客户端仅预测交互；未命中结构、处于冷却或已有任务时均不消耗）。

> **重要语义**：结构回溯是重新运行结构放置而非历史快照，会覆盖玩家改建并重复生成战利品与实体。合成配方、双层冷却（物品 `20t` / 结构 `48000t`）、随机序列重放与行为边界详见[方块与物品机制细节](../internals/blocks-items-details.md)。

## 8. 其他材料物品与金币修复

两平台在原版铁砧的材料适用性检查中接纳古代金币。原版规则处理耐久恢复、金币消耗、已有惩罚计费、重命名与价格上限。金币修复产物保留目标物品原有的 `REPAIR_COST`。 [铁砧接入](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/mixin/container/AnvilMenuMixin.java)

| 物品 | 用途说明 |
|---|---|
| 古代金币 | 解析仪充能、铁砧万能修复、流浪商人交易（1 换 5 绿宝石）、猫猫商人货币 |
| 失落书页 / 基页 | 基页由瓶子草合成；两者与书在锻造台合成为随机附魔书（见[附魔系统](enchantment.md)） |
| 猫之手 | 绑定玩家 UUID 的猫族信物（见[猫族关系系统](cat-favor.md)） |
| 猫之瞳 | 置于背包、饰品栏或标本箱内激活附魔揭示、铁砧结算预览和砂轮返还预览 |
| 花火粉 | 2 火把花无序合成为 4 花火粉；作燃料可烧炼 `800t`（4 个物品）；与木棍合成 2 火把（**刻意不加入 `minecraft:coals` 标签**，防止被原版配方识别为煤炭而产出 4 个火把） |
| 考古笔记 | 右键或按 `C` 打开笔记 GUI（数据挂接于玩家存档而非物品自身） |

## 9. 咕噜荆芥

[`PurrmintCropBlock`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/block/PurrmintCropBlock.java) 沿用火把花的成熟替换模式：幼苗保留 `age=0/1/2`，最后一步由 `getStateForAge` 返回 [`PurrmintBlock`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/block/PurrmintBlock.java) 的默认状态。自然生长、骨粉和原版蜜蜂均调用这个入口，成熟形态使用独立方块与 `stage_3` 模型。

- **生长与存活**：种子只种在耕地上；幼苗忽略亮度，保留火把花的随机生长节奏、湿润耕地加速和相邻种植影响。两平台的原版生长速度辅助方法签名不同，因此耕地算法由 `PurrmintCropBlock` 共用。骨粉固定推进一个阶段。
- **蜜蜂接线**：幼苗加入 `minecraft:crops`，经原版 `minecraft:bee_growables` 进入蜜蜂生长目标；携带花粉且巢有效的蜜蜂按原版行为概率推进一个阶段。
- **种子来源与掉落**：[`SnifferDiggingLoot`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/injection/SnifferDiggingLoot.java) 提供独立追加池，由两平台的 `SnifferDiggingLootInjection` 接入 `minecraft:gameplay/sniffer_digging`，同名数据包表也追加。原有池保留，咕噜荆芥种子以 `50%` 概率额外掉落。未成熟幼苗破坏返还一个种子；成熟植株掉自身。
- **盆栽与渲染**：[`PottedPurrmintBlock`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/block/PottedPurrmintBlock.java) 继承原版 `FlowerPotBlock`，保留放入、取出及破坏交互。Fabric 在客户端入口登记 `cutout`，NeoForge 读取模型中的 `render_type`；运行资源统一使用 `unsuspiciousblock` 命名空间。
- **光环源生命周期**：成熟植株和盆栽通过服务端 `onPlace` / `onRemove` 向 `BlockAuras` 登记实际新状态，幼苗不登记。两平台区块加载恢复存档中的源，卸载移除跨区块覆盖，世界及服务器停止释放瞬态索引。空间查询与怪物驱避见[实体与 AI](entities-world.md)的「区域光环」。

灵猫药水使用原版普通、喷溅和滞留瓶，基础、延长和强化变体保存在 `POTION_CONTENTS`。两平台在酿造注册事件中调用 `PurrmintPotionBrewing`，把粗制药水加咕噜荆芥，以及红石粉延长、萤石粉强化加入原版酿造表。换瓶、药箭、创造栏和 JEI 查表使用原版物品身份。[酿造注册](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/potion/PurrmintPotionBrewing.java)

客户端按瓶型和药水变体选择专属模型。Fabric 和 NeoForge 各自加载独立模型资源，渲染时从当前烘焙结果查询。专属全彩图所在层保留其原色，普通药水及其他药水变体按各自模型绘制。[药水模型](../../../common/src/main/java/com/meteorite/unsuspiciousblock/client/render/PurrmintPotionModels.java)
- **剪刀采剪花枝**：`PurrmintBlock#useItemOn` 结合原版 `Items.SHEARS`、`instanceof ShearsItem`、`#c:tools/shear`（`ModItems.COMMON_SHEAR_TOOLS`）与 `Services.PLATFORM.canShearBlock`（NeoForge 检查 `ItemAbilities.SHEARS_HARVEST` / `SHEARS_TRIM`）识别剪刀，并经目标幼苗状态（`age=1`）的 `canSurvive` 确认植株位于耕地上；满足条件时弹出 1–3 个 `ModItems.PURRMINT_SPRIG`、以 `UPDATE_ALL` 退化回 `PurrmintCropBlock(age=1)`（同步触发 `onRemove` 注销光环源）、播放 `SoundEvents.GROWING_PLANT_CROP` 并扣除 1 点耐久。`ShearsDispenseItemBehaviorMixin` 在原版发射器未命中蜂巢或实体时复用 `PurrmintBlock.tryShearByDispenser` 支持自动修剪。咕噜荆芥花枝两端均注册为 `65%` 堆肥概率（Fabric 通过 `CompostingChanceRegistry`，NeoForge 通过 `data/neoforge/data_maps/item/compostables.json`）。
- **迷之炖菜**：原版配方用 `#minecraft:small_flowers` 物品标签匹配花枝，合成时调用 `PurrmintSprigItem#getSuspiciousEffects` 读取哈气效果。[`HissingEffect`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/effect/HissingEffect.java) 在服务端判定近身目标，击退后由原版效果更新流程移除。

## 10. 配方与熔炼

[`ModRecipeSerializers`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/recipe/ModRecipeSerializers.java) 沿用「清单 + 回调」注册自定义合成序列化器。

- **不可疑方块合成**：`UnsuspiciousCarrier`（`SAND` / `GRAVEL`）作为空方块制作（`UnsuspiciousCreationRecipe`）与封存（`UnsuspiciousSealingRecipe`）的共用载体；序列化器清单以 `(UnsuspiciousCarrier, CraftingKind)` 为键建立映射，初始化时校验重复与缺失组合，配方直接从同一映射获取对应序列化器。
- **陶片熔炼**由 [`ReloadableServerResourcesMixin`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/mixin/recipe/ReloadableServerResourcesMixin.java) 在服务端绑定标签后调用 [`SherdSmeltingRecipes`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/recipe/SherdSmeltingRecipes.java)。每次加载按 `#minecraft:decorated_pot_sherds` 生成原版 `SmeltingRecipe`，配方 ID 包含纹饰的命名空间和路径，同名数据包配方优先。两平台的 `sherdIngredient` 只比较完整的 `POT_DECORATIONS` 值。仅缺少该组件时烧成红砖，组件存在但纹饰不在标签内、各面不同或全为空时均保留坯件。互斥条件也适用于熔炉优先重试上次配方的情形。
- **陶罐烧制**由 [`UnfiredDecoratedPotBlockEntity`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/blockentity/UnfiredDecoratedPotBlockEntity.java) 在服务端推进。正下方方块须属于 [`#unsuspiciousblock:pottery_heat_sources`](../../../common/src/main/resources/data/unsuspiciousblock/tags/block/pottery_heat_sources.json)，带 `lit` 属性的热源须点燃。每半秒采样环境，邻近方块变更、坯体含水及成型前立即复核。干燥且有热源时累计 30 秒成型；失去热源时以升温 `1/4` 的速率缓慢回退；露天淋雨、坯体含水或六面邻水时优先阻断升温（即使有热源也无法增加进度），并以升温 `3` 倍的速率迅速冷却。
  - 区块保存 `Decorations` 与 `FiringProgress`。取回坯件仅保留纹饰。成型时原位替换为原版陶罐，继承水平朝向与含水状态，通过 `DecoratedPotBlockEntity#setFromItem` 传递四面纹饰。
  - [`UnfiredDecoratedPotBlock`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/block/UnfiredDecoratedPotBlock.java) 在进度跨越 33% 和 66% 时切换 `firing_stage`。客户端按阶段显示材质和光照，随机动画复用环境判定。准星状态和热源展示见[第三方联动](../foundation/config-and-integrations.md)。
- **失落书页锻造**：不走此清单，由数据配方 `enchant_book_smithing.json` 与 `SmithingMenuMixin` 协同触发（见[附魔系统](enchantment.md)）。

## 11. 扩展点

- **新增物品 / 方块**：按[注册架构](../foundation/registration.md)在 `ModItems` / `ModBlocks` 清单添加一行。
- **新增迷之炖菜花材**：将物品加入[小型花标签](../../../common/src/main/resources/data/minecraft/tags/item/small_flowers.json)，并实现 `SuspiciousEffectHolder`。物品先于效果注册，参照 [`PurrmintSprigItem`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/item/PurrmintSprigItem.java) 在查询时读取 `ModEffects` 句柄。
- **新增便携容器**：实现 `PortableContainer` 接口提供第一层物品流与写回逻辑，`CarriedItems` 自动将其纳入查询范围。
- **新增封存方块**：参考 `UnsuspiciousBlock` 与 `SealedContents` 读写 `CONTAINER` 组件。
- **新增自定义配方序列化器**：实现 `RecipeSerializer` 并在 `ModRecipeSerializers` 清单登记，同步添加 `data/unsuspiciousblock/recipe/*.json`。
- **新增淘盘**：新增 `PanProfile` 并在 `ModItems` 选用 `Category.PAN`（见[淘洗系统](panning.md)）。

## 12. 约束与陷阱

- **花火粉禁止加入 `minecraft:coals` 标签**：否则会命中原版火把配方，导致火把产出翻倍。
- **考古铲必须潜行才能破坏可疑方块**：非潜行下仅显示裂纹而不完成破坏或连挖，属防误操作刻意设计。
- 淘盘起手校验工具支持的变体，持续与结算复用同一个目标会话。[淘洗系统](panning.md)
- **结构回溯不是快照回档且不跨停服续跑**：任务仅驻留内存，停服即取消且已写入区块不回滚；会覆盖玩家建筑并重新产生容器/实体。

## 13. 相关文档

- [方块与物品机制细节](../internals/blocks-items-details.md)
- [注册架构](../foundation/registration.md)
- [考古笔记系统](journal.md)
- [战利品表系统](loottable.md)
- [淘洗系统](panning.md)
- [猫族关系系统](cat-favor.md)
- [附魔系统](enchantment.md)
- [客户端与 GUI](client-ui.md)
- [配置与第三方联动](../foundation/config-and-integrations.md)
