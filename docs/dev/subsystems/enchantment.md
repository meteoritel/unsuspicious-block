# 附魔系统

> `core/enchantment/` 包的架构：数据驱动附魔定义、统一效果调度框架、泥底打捞条件注入、失落书页锻造随机池及猫之瞳附魔台揭示。
> 本文件是附魔子系统的权威入口。Mixin 注入点见[Mixin 边界与接线](../foundation/mixin.md)；平台事件 SPI 见[平台抽象](../foundation/platform-spi.md)。

## 1. 代码地图

| 层 | 位置 |
|---|---|
| 附魔数据 | `data/unsuspiciousblock/enchantment/*.json`（1.21 数据驱动附魔定义） |
| 附魔 Key | `core/enchantment/ModEnchantments.java`（4 个 `ResourceKey<Enchantment>`） |
| 效果框架 | `core/enchantment/framework/`：`EnchantmentManager`、`EnchantmentEffects`、`effect/`、`trigger/`、`builtin/`（`FossilHunterEffect`、`TextileRecoveryEffect`、`PrecisionExcavationEffect`） |
| 剪羊毛接入 | Fabric 的 `SheepMixin` 与 `NeoForgeEnchantmentEventAdapter` 创建共用触发上下文 |
| 泥底打捞门槛 | `ToolEnchantmentCondition`，平台声明见[战利品注入](loottable.md#62-自定义条件) |
| 失落书页锻造 | `core/enchantment/EnchantedBookRoller.java`；配方 `data/unsuspiciousblock/recipe/enchant_book_smithing.json` |
| 附魔揭示 | `core/enchantment/reveal/`：`EnchantmentRevealManager`、`EnchantmentRevealConditions`、`IEnchantmentRevealCondition` |
| 客户端展示 | `client/enchantment/EnchantmentRevealClientState.java`、`client/mixin/EnchantmentScreenMixin` |
| 网络 | `SyncEnchantmentRevealListPayload`（见[网络与同步](../foundation/network.md)） |
| Mixin | `core/mixin/enchantment/EnchantmentMenuMixin`、`core/mixin/container/{SmithingMenuMixin,ItemCombinerMenuMixin}`、`client/mixin/EnchantmentScreenMixin`；Fabric 端另有 `platform/mixin/interaction/{BrushableBlockEntityMixin,SheepMixin}` |

## 2. 核心数据流

### 2.1 效果框架（副作用与值变换）

```mermaid
flowchart TD
    Evt["方块采掘、剪羊毛、刷拭"] --> Ctx["记录统一 TriggerContext"]
    Ctx --> Dispatch["EnchantmentManager.dispatch / dispatchValue(triggerType, ctx)"]
    Dispatch --> Lookup["查表取该 TriggerType 下所有注册项"]
    Lookup --> Holder["lookupEnchantment(registryAccess, key) 获取 Holder"]
    Holder --> Level{"findEnchantmentLevel > 0?"}
    Level -->|"否"| Skip["跳过"]
    Level -->|"是"| Apply["执行 effect.apply(EffectContext) (dispatchValue 按链式依次传递变换结果)"]
```

### 2.2 附魔揭示（猫之瞳）

```mermaid
flowchart LR
    Slots["EnchantmentMenu.slotsChanged (EnchantmentMenuMixin 拦截)"] --> Check["EnchantmentRevealManager.shouldReveal"]
    Check -->|"任一揭示条件为 true"| Server["服务端计算完整原版 getEnchantmentList"]
    Server --> Sync["S2C SyncEnchantmentRevealListPayload"]
    Sync --> Client["EnchantmentRevealClientState — 在附魔台悬停时渲染完整列表"]
```

### 2.3 泥底打捞（条件注入）

```mermaid
flowchart LR
    Fish["钓鱼父表 minecraft:gameplay/fishing"] --> Gate["注入处的 ToolEnchantmentCondition"]
    Gate -->|"通过"| Child["抽取泥底打捞子表"]
```

## 3. 关键类

| 类 | 职责 |
|---|---|
| `ModEnchantments` | 集中定义 4 个附魔的 `ResourceKey` |
| `EnchantmentManager` | 调度中枢，维护按 `TriggerType` 分组的 `EFFECT_REGISTRY` 与 `VALUE_EFFECT_REGISTRY` |
| `EnchantmentEffects` | 内建效果集中注册入口，由 `UnsuspiciousBlockCommon.init()` 调用 |
| `EnchantmentEffect` / `EnchantmentValueEffect<T>` | 副作用接口（`void apply`）与值变换接口 |
| `TriggerType` / `TriggerContext` / `EffectContext<T>` | 触发类型、触发上下文与执行效果上下文 |
| `FossilHunterEffect` / `TextileRecoveryEffect` / `PrecisionExcavationEffect` | 化石猎手（`BLOCK_BREAK`）、织物采集（`ENTITY_SHEAR`）、精准发掘（`BRUSH_ITEM_DROP`） |
| `EnchantedBookRoller` | 失落书页锻造随机附魔生成（仅服务端运行） |
| `EnchantmentRevealManager` | 附魔揭示条件注册表与综合判定 |
| `EnchantmentRevealClientState` | 接收并缓存附魔台完整候选列表 |

## 4. 数据驱动附魔定义

[`ModEnchantments`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/enchantment/ModEnchantments.java) 仅持有以下 4 个 `ResourceKey<Enchantment>`，具体属性（适用物品、稀有度、最大等级与互斥 Tag）完全定义在 `data/unsuspiciousblock/enchantment/*.json` 中，运行期经 `RegistryAccess` 查找 `Holder<Enchantment>`：

| Key | 附魔名称 | 适用工具 | 实现机制 |
|---|---|---|---|
| `mud_dredging` | 泥底打捞 I–III | 钓鱼竿 | 战利品表条件注入 |
| `textile_recovery` | 织物采集 | 剪刀 | 效果框架（副作用） |
| `precision_excavation` | 精准发掘 I–III | 刷子 | 效果框架（值变换） |
| `fossil_hunter` | 化石猎手 | 镐 | 效果框架（副作用） |

## 5. 效果框架与内建附魔

[`TriggerType`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/enchantment/framework/trigger/TriggerType.java) 目前包含三种触发类型，在 [`EnchantmentEffects.registerAll`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/enchantment/framework/EnchantmentEffects.java) 中注册绑定：

```java
EnchantmentManager.register(BLOCK_BREAK, FOSSIL_HUNTER, new FossilHunterEffect());
EnchantmentManager.register(ENTITY_SHEAR, TEXTILE_RECOVERY, new TextileRecoveryEffect());
EnchantmentManager.registerValueEffect(BRUSH_ITEM_DROP, PRECISION_EXCAVATION, new PrecisionExcavationEffect());
```

原版 Mixin 与 Loader 的事件接入各自创建 `TriggerContext` 并交给调度器。

### 5.1 化石猎手 (`FossilHunterEffect`)

`ServerPlayerGameModeMixin` 在成功采掘自然骨块时派发 `BLOCK_BREAK`，附魔等级取破坏前的工具快照。标记随实际移除清理，见[自然骨块追踪](../internals/entities-world-details.md)。

[`FossilHunterEffect`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/enchantment/framework/builtin/FossilHunterEffect.java) 在开启方块掉落时按 `50%` 概率执行，使用当前维度的骨块战利品表与 `BLOCK` 参数集。产出通过 `LootCapture` 立即结算考古笔记，再作为物品掉落。

### 5.2 织物采集与精准发掘

- **`TextileRecoveryEffect`**：剪羊毛时额外掉落 `1–3` 根线（副作用）。
- **`PrecisionExcavationEffect`**：刷拭可疑方块出物时，按等级（`28%` / `44%` / `60%`）使本次掉落列表翻倍（值变换）。

## 6. 泥底打捞（条件注入）

钓鱼抽取时，`ToolEnchantmentCondition` 读取鱼竿附魔等级。I 级的触发率为 20%，每升一级增加 10 个百分点。平台注入与考古笔记入口见[自定义条件](loottable.md#62-自定义条件)。

- **表与群系分支**。泥底打捞主表始终保留基础沉积物候选。开阔水域通过 `alternatives` 加入一个地区子表候选，沼泽优先选择 `swamp`，其余群系回落到 `common`。常规子表以 `group` 共用群系条件，各物品保留自己的权重、品质和函数。
- **沉船木桶**。海洋或海滩可打捞出木桶物品。两种木桶各自经 `set_loot_table` 绑定 `chests/shipwreck_map` 或 `chests/shipwreck_treasure`，开桶时生成原版箱子战利品。
- **时序前提**：`ToolEnchantmentCondition` 类型必须在 `UnsuspiciousBlockCommon.init()` 之前注册完成（见[架构总览](../foundation/architecture.md)）。

## 7. 失落书页锻造 (`EnchantedBookRoller`)

玩家在锻造台放入**基页 + 书 + 失落书页**（数据配方 `enchant_book_smithing.json` 产出带 `unsuspiciousblock_pending_enchant` 标记的临时附魔书），取出时由 `EnchantedBookRoller` 鉴定实际交付的物品栈并清除待鉴定键。普通取出由 `SmithingMenuMixin` 接入，快速移动在 `ItemCombinerMenuMixin` 找到空槽后鉴定，再执行原版扣料。

```mermaid
flowchart TD
    Roll["EnchantedBookRoller.roll(book, random, registries)"] -->|"20% 概率"| ModOnly["仅模组附魔 (随机 1 种模组附魔，等级 1 ~ maxLevel)"]
    Roll -->|"30% 概率"| Both["混合附魔 (1 种模组附魔 + 10~20 经验等级原版附魔)"]
    Roll -->|"50% 概率"| VanillaOnly["纯原版附魔 (15~35 经验等级原版附魔)"]
```

原版附魔从 `EnchantmentTags.IN_ENCHANTING_TABLE` 池中抽取（以普通书作为探针调用 `EnchantmentHelper.selectEnchantment` 以接受全部附魔台可用附魔）。

## 8. 附魔揭示（猫之瞳）

- **服务端权威**：完整附魔候选列表由服务端计算并通过网络包下发，客户端仅缓存渲染，防止双端 `RegistryAccess` 差异引起预测不一致。
- **条件扩展**：[`EnchantmentRevealConditions.register`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/enchantment/reveal/EnchantmentRevealConditions.java) 默认注册“个人携带范围（含标本箱/饰品栏）存在猫之瞳”条件；外部可通过 `EnchantmentRevealManager.registerCondition` 注册更多揭示条件。
- 猫之瞳驱动的铁砧结算和砂轮返还预览见[客户端与 GUI](client-ui.md)。

## 9. 扩展点

- **新增附魔**：在 `data/unsuspiciousblock/enchantment/` 添加定义 JSON → 在 `ModEnchantments` 添加 `ResourceKey` → 同步补充 `en_us.json` 与 `zh_cn.json`（遵循[文本格式规范](../foundation/text-format.md)）。
- **新增附魔效果**：实现 `EnchantmentEffect` 或 `EnchantmentValueEffect<T>` 并在 `EnchantmentEffects.registerAll` 注册；如需新触发时机，在 `TriggerType` 登记并接入实际触发点，核对双 Loader 的事件时序。
- **新增附魔揭示条件**：实现 `IEnchantmentRevealCondition` 并向 `EnchantmentRevealManager.registerCondition` 登记。
- **调整失落书页分布**：修改 `EnchantedBookRoller.roll` 的概率分支与经验等级范围。

## 10. 约束与陷阱

- **附魔数值属性保留在数据包**：代码层仅持有 `ResourceKey`，禁止在 Java 代码中硬编码附魔等级上限或互斥列表。
- **新触发类型必须双端接入**：缺一端事件适配会导致该附魔在对应 Loader 下完全失效。
- **泥底打捞由战利品条件驱动**。修改触发门槛时同步更新两个 Loader 的注入声明。
- **附魔等级影响概率**。附魔函数及场景条件使用其适用的等级范围。求值读到的等级范围变化时，重新计算受影响的观测。

## 11. 相关文档

- [战利品表系统](loottable.md)
- [考古笔记系统](journal.md)
- [实体与 AI](entities-world.md)
- [网络与同步](../foundation/network.md)
- [客户端与 GUI](client-ui.md)
- [Mixin 边界与接线](../foundation/mixin.md)
