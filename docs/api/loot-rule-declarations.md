# 战利品规则数据包

考古笔记在资源重载时读取声明。声明为目录补充条件说明、候选物品及概率证据，实际掉落仍由生效战利品表和 Loader 执行。

同一目标以数据包加载顺序决定覆盖。修改器声明在同包内还可用 `priority` 决定覆盖，默认值为 0。最高优先级冲突时该目标使用常规分析。修改后执行 `/reload`。

## 自定义条件说明

Fabric 和 NeoForge 共用 `data/<namespace>/unsuspiciousblock/loot_condition_descriptions/<path>.json`。目标是已注册的 `LootItemCondition` 类型。Java 描述器和已支持的平台条件优先。

```json
{
  "schema_version": 1,
  "condition_type": "example:moon_phase",
  "category": "world_fact",
  "label_key": "example.condition.moon_phase",
  "field_bindings": [
    {"arg_index": 0, "codec_path": "$.phase", "format": "literal"}
  ]
}
```

- `category` 接受 `world_fact` 和 `custom`。前者将数值缺口归为世界事实。两者都沿用未知求值，单凭文案不会签发场景选项。
- `field_bindings` 可省略。参数从零连续编号。当前接受字符串、数字和布尔字面量。翻译键由资源包提供。
- 字段路径从生效条件的 Codec 输出读取，支持 `$.field.child` 和显式数组展开 `$.entries[].id`。条件参数需要一个值。绑定失败时玩家看到通用条件说明，高级提示可查看条件 ID。

## NeoForge 修改器声明

将声明放在 `data/<namespace>/unsuspiciousblock/loot_modifier_rules/<path>.json`。填写实际启用的 `target_modifier` 及其 Codec 类型 `target_modifier_type`。版本 1 支持有序的 `branches`，版本 2 加入 `candidates`，版本 3 加入 `condition_bindings`，版本 4 支持量化说明及装备必要条件。各字段可独立填写。目标和类型可跨保持相同契约的模组版本生效。可选的 `mod_version` 将声明限制在单个版本。 [Lantea 示例](../../neoforge/src/main/resources/data/unsuspiciousblock/unsuspiciousblock/loot_modifier_rules/lantea_sandstone_tablets.json)

| 字段 | 语义 |
|---|---|
| `requires_origin`、`requires_player` | 声明执行分支的上下文要求。玩家要求为真实服务端玩家。 |
| `branches[].tables` | 选择 `prefix`、`ids` 或 `from_codec_id_list`。前缀匹配表路径，名单使用完整资源 ID。仅提供说明时省略此字段即沿用分析范围。 |
| `branches[].operation` | `append` 保留前序掉落，`replace` 以候选替换，`clear` 返回空列表。`replace_archaeology` 在 `archaeology/` 表替换，在其他适用表追加。 |
| `branches[].items` | `from_codec_item_list` 绑定封闭候选名单。`ids` 声明开放候选，分析继续保留名单外产物的可能。两种名单都使用注册物品 ID。清空和纯说明分支省略此字段。 |
| `branches[].location_structures` | `from_codec_id_list` 绑定结构 ID 或 `#namespace:tag`。 `when_absent` 可为缺省字段提供显式列表。匹配使用结构部件。 |
| `branches[].probability` | `mode` 使用 `world_fact`。 `upper_bound_from_codec` 表示已知的 `LootContext.nextFloat()` 触发率上界。 `seed_threshold_from_codec` 表示地点种子门槛，零值排除该分支。 |
| `branches[].world_conditions` | `key` 指向玩家可读文案。`threshold_from_codec` 可绑定格式化门槛。设置 `assumption: true` 将该事实签发为场景三态选项，默认未指定。设为成立时仍执行声明的概率门槛，设为不成立时排除该分支。缺省 `assumption` 时该行提供说明。 |
| `branches[].counts_for_completion` | 默认 `true`。设为 `false` 后，掉落仍可显示、搜索、解锁并记日志。该签名具备其他常规路径时仍计入完成度。 |

分支按 JSON 顺序判定表范围和地点条件。前序分支取得执行资格后占用对应范围。封闭候选须覆盖该路径的全部新增产物，替换和清空须符合实际列表操作。

完整的通用证据优先。全未知和部分未知路径都按表、上下文参数和地点拆分，声明补充交集内仍缺失的证据，余集保留通用结果。分支绑定失败时诊断包含分支 ID 和字段原因。已取得的前序范围继续约束后续分支，能证明独立的后续分支仍可绑定。表范围无法绑定时，通用结果覆盖剩余分支。

### 量化分支

版本 4 的 `probability.mode` 支持 `exact` 和 `weighted_pool`。两者指定 `chance` 或 `chance_from_codec`，取值为 0 到 1。表范围使用显式 ID 或路径前缀。通用分析先确定已证的效果、随机质量和产物。匹配到未知路径的声明在候选获取路径和场景的模组联动说明中显示数据包、声明文件、分支、目标规则和声明数值。实际概率沿修改器顺序求值，依据最终列表的可证结果发布精确值、区间、参考值或未知。声明概率为零时仍可查看联动说明。

- `exact` 支持 `append`、`replace` 和 `clear`。追加与替换用 `items.ids` 提供封闭产物，清空使用空列表。
- `weighted_pool` 使用 `append` 和有序的 `probability.entries`。每项填写一个 `item` 或 `tag`、有限正 `weight`，以及可选的 `conditions`。标签成员按 ID 排序展开，每个成员继承该项的权重。重复项各自保留权重。权重描述声明中的一次加权单选，适用条件随候选展示。

```json
{
  "schema_version": 4,
  "target_modifier": "example:treasure",
  "target_modifier_type": "example:treasure",
  "branches": [
    {
      "id": "chest_treasures",
      "tables": {
        "ids": [
          "minecraft:chests/ancient_city"
        ]
      },
      "operation": "append",
      "probability": {
        "mode": "weighted_pool",
        "chance": 0.2,
        "entries": [
          {
            "item": "minecraft:amethyst_shard",
            "weight": 2
          },
          {
            "item": "minecraft:echo_shard",
            "weight": 1
          }
        ]
      }
    }
  ]
}
```

### 装备必要条件

版本 4 的内联 `condition_bindings` 可为场景假设附上 `necessary_equipped_item` 对象。对象填写 `provider: "curios"`、注册物品 `item` 及 `player`。玩家角色使用 `this_entity`、`attacking_entity` 或 `this_then_attacking`。绑定需要捕获路径证实作用角色。主动读取当前状态时，完整功能槽查询确认缺少物品才把假设赋为假。装备存在或查询无法完成时保留手动值。

### 整合包示例

将以下资源放在 `data/example/unsuspiciousblock/loot_modifier_rules/clear.json`。填写实际 GLM ID、Codec 类型、版本、适用表和资源包翻译键，再执行 `/reload`。示例中的触发取决于玩家状态，因此使用 `world_fact`。

```json
{
  "schema_version": 1,
  "target_modifier": "example:clear_chest",
  "target_modifier_type": "example:clear_chest",
  "mod_version": "1.2.0",
  "branches": [
    {
      "id": "clear_chest",
      "tables": {"ids": ["minecraft:chests/buried_treasure"]},
      "operation": "clear",
      "probability": {"mode": "world_fact"},
      "world_conditions": [{"key": "example.loot.clear_chest"}]
    }
  ]
}
```

使用 `descriptions_only: true` 可沿用通用分析的范围和数值，并为具备世界依赖且操作匹配的路径补充条件文案。纯说明分支的 `world_conditions` 使用普通文案。

### 补充未知条件

版本 3 的 `condition_bindings` 为每项指定唯一的 `id`。填写 `condition_type` 时，按条件注册 ID 与可选的 `matches` 完整 Codec 对象，匹配唯一一个尚未解析的外层条件。用 `predicate` 提供谓词，或用 `predicate_from_codec` 从生效修改器的 Codec 输出读取一个谓词。

内联条件填写 `effect: "append"` 或 `effect: "clear"`，匹配尚未确定触发条件的对应列表效果。可用 `tables` 指定显式 ID 或路径前缀，省略时沿用匹配路径范围。填写 `predicate` 或 `assumption` 之一。后者使用语言键签发可选的场景前提，默认未指定。已证明的随机门槛继续参与计算。默认 `completes_trigger: true` 表示该绑定补全触发条件，相交的多个残余分支会报告冲突。设为 `false` 则保留其他未确定的条件，场景中明确排除该前提仍可排除对应路径。 [天气示例](../../tools/probes/loot_injection/glm-fallback/data/usb_loot_probe/unsuspiciousblock/loot_modifier_rules/bindings.json) · [Greed 场景前提](../../neoforge/src/main/resources/data/unsuspiciousblock/unsuspiciousblock/loot_modifier_rules/relics_greed_loot.json)

谓词支持位置、时段、天气、实体属性、方块状态和 `unsuspiciousblock:loot_world`。后者用 `predicate` 包裹地点相关条件，可通过 `entity` 指定实体角色所在的世界，并用 `truncate_origin` 选择向零取整的原点。 [条件定义](../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/condition/LootWorldCondition.java)

### 补充开放候选

候选记录补充产物名单仍开放的路径，包括列表操作已确定且仅识别到部分可能物品的路径。候选沿用活跃规则的作用范围和概率证据。重叠记录可汇入同一目录条目，各自的获取条件可查。已证明无效果或拥有封闭产物名单的路径沿用已知结果。 [内置 Relics 声明](../../neoforge/src/main/resources/data/unsuspiciousblock/unsuspiciousblock/loot_modifier_rules/relics_relic_loot.json)

```json
{
  "schema_version": 2,
  "target_modifier": "example:chest_rewards",
  "target_modifier_type": "example:weighted_rewards",
  "candidates": [
    {
      "id": "overworld_rewards",
      "tables": {"ids": ["minecraft:chests/buried_treasure"]},
      "items": ["example:charm", "#example:buried_treasure_rewards"],
      "conditions": [
        {"condition": "minecraft:location_check", "predicate": {"dimension": "minecraft:overworld"}}
      ]
    }
  ]
}
```

| 字段 | 语义 |
|---|---|
| `id` | 同一资源内唯一。绑定失败时日志列出资源和记录 ID，其余有效记录继续绑定。 |
| `tables` | 使用完整战利品表 ID 列表 `ids`，或带命名空间的路径前缀 `prefix`，如 `minecraft:chests/`。 |
| `items` | 物品 ID 或以 `#` 开头的物品标签。使用与该表范围对应的候选名单。 |
| `conditions` | 可选的原版 `minecraft:location_check` 列表。记录的条件随获取路径显示。 |
| `counts_for_completion` | 默认 `false`。已知候选仍可显示、搜索和追踪。为经确认的常规产物显式启用时，该路径计入完成度。 |

## 物品变体声明

考古笔记默认把同一物品 ID 的产物合并为一张卡。出现概率按一次抽取的最终列表至少包含一份该物品计算。各路径的数量、生成效果与来源继续显示在获取说明里。

Fabric 和 NeoForge 从 `data/<namespace>/unsuspiciousblock/journal_item_variants/<path>.json` 读取逐物品声明。声明列出用于区分可收集变体的组件。优先级高的数据包按物品 ID 覆盖整条声明。同一优先级的数据包内有互相竞争的有效文件时，服务器日志列出冲突，目标使用默认物品 ID 合并。

```json
{
  "schema_version": 1,
  "item": "example:relic",
  "components": ["example:engraving"]
}
```

`item` 是服务端已注册的物品 ID，`components` 由该端注册且支持持久化的组件 ID 组成。选择玩家可以辨认且值稳定的组件。空数组让同一物品回到按 ID 合并。服务器配置的组件排除项与 `#unsuspiciousblock:journal_item_identity` 仍可收窄声明结果。名称未变化的变体可以在预览栈的提示中查看组件提供的说明。 [内置药水声明](../../common/src/main/resources/data/unsuspiciousblock/unsuspiciousblock/journal_item_variants/potion.json) · [物品标签](../../common/src/main/resources/data/unsuspiciousblock/tags/item/journal_item_identity.json)

## 表的自然生成环境

Fabric 和 NeoForge 读取 `data/<namespace>/unsuspiciousblock/loot_table_context_priors/<path>.json`。版本 1 使用 `tables.ids` 绑定生效表，`default_context` 可为配置对象或显式 `null`（高优先级数据包通过显式 `null` 按包序干净清除目标表的内置预设且不产生警告）。当 `default_context` 为对象时，必填 `world`（`loot_context`、`this_entity` 或 `attacking_entity`）与 `dimension`，可选声明 `structures`（服务端 `Registries.STRUCTURE` 结构 ID 列表，动态展开对应 `Structure.biomes()` 并集）与 `biomes`（群系 ID 或 `#namespace:path` 群系标签列表）；`origin_rounding`（`floor` 或 `truncate`）对 `loot_context` 与 `this_entity` 为可选字段（零偏移原点同步覆盖两种取整），对携带显式群系的 `attacking_entity` 按需校验。

展开后的原始群系并集优先与目标维度的自然可达群系求交集，交集为空时回退保留原始并集以兼容超平坦或单一群系存档；未声明显式群系来源的仅限维度预设在求值与分支推导时自动按该维度可达群系收窄群系域，同时界面摘要仅显示维度名。自然生成地预设仅在实际游戏入口（`Kind.ENTRY`）生效，纯表内预览与沿第三方父表下钻的子表继续遵循调用方上下文；玩家可随时切换至「自选场景」或使用「同步自身」读取当前所在地点。内置预设通过 `structures` 覆盖主流原版结构箱表（地牢保持仅限主世界维度，废弃传送门与出生奖励箱保持未绑定）。 [内置远古城市预设](../../common/src/main/resources/data/unsuspiciousblock/unsuspiciousblock/loot_table_context_priors/ancient_city.json) · [内置埋藏的宝藏预设](../../common/src/main/resources/data/unsuspiciousblock/unsuspiciousblock/loot_table_context_priors/buried_treasure.json) · [内置地牢预设](../../common/src/main/resources/data/unsuspiciousblock/unsuspiciousblock/loot_table_context_priors/simple_dungeon.json)
