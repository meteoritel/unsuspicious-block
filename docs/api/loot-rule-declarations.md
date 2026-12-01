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

在 `data/<namespace>/unsuspiciousblock/loot_modifier_rules/<path>.json` 中设置 `schema_version: 1`、`target_modifier`、`target_modifier_type` 和有序的 `branches`。目标 ID 匹配实际启用的 GLM，类型匹配分发 Codec 输出。可用 `mod_version` 精确匹配目标 ID 命名空间对应的模组版本。内置 Lantea 声明展示了怎样从生效 Codec 绑定表范围、候选和概率上界。 [Lantea 示例](../../neoforge/src/main/resources/data/unsuspiciousblock/unsuspiciousblock/loot_modifier_rules/lantea_sandstone_tablets.json)

| 字段 | 语义 |
|---|---|
| `requires_origin`、`requires_player` | 整条规则的上下文要求。玩家要求为真实服务端玩家。 |
| `branches[].tables` | 选择 `prefix`、`ids` 或 `from_codec_id_list`。前缀匹配表路径，名单使用完整资源 ID。仅提供说明时省略此字段即沿用分析范围。 |
| `branches[].operation` | `append` 保留前序掉落，`replace` 以候选替换，`clear` 返回空列表。`replace_archaeology` 在 `archaeology/` 表替换，在其他适用表追加。 |
| `branches[].items` | `from_codec_item_list` 绑定封闭候选名单。`ids` 声明开放候选，分析继续保留名单外产物的可能。两种名单都使用注册物品 ID。清空和纯说明分支省略此字段。 |
| `branches[].location_structures` | `from_codec_id_list` 绑定结构 ID 或 `#namespace:tag`。 `when_absent` 可为缺省字段提供显式列表。匹配使用结构部件。 |
| `branches[].probability` | `mode` 使用 `world_fact`。 `upper_bound_from_codec` 表示已知的 `LootContext.nextFloat()` 触发率上界。 `seed_threshold_from_codec` 表示地点种子门槛，零值排除该分支。 |
| `branches[].world_conditions` | `key` 指向玩家可读文案。`threshold_from_codec` 可绑定格式化门槛。设置 `assumption: true` 将该事实签发为场景三态选项，默认未指定。设为成立时仍执行声明的概率门槛，设为不成立时排除该分支。缺省 `assumption` 时该行提供说明。 |
| `branches[].counts_for_completion` | 默认 `true`。设为 `false` 后，掉落仍可显示、搜索、解锁并记日志。该签名具备其他常规路径时仍计入完成度。 |

分支按 JSON 顺序判定表范围和地点条件。前序分支取得执行资格后占用对应范围。封闭候选须覆盖该路径的全部新增产物，替换和清空须符合实际列表操作。

完整的通用证据优先。全未知和部分未知路径都按表、上下文参数和地点拆分，声明补充交集内仍缺失的证据，余集保留通用结果。分支绑定失败时诊断包含分支 ID 和字段原因。已取得的前序范围继续约束后续分支，能证明独立的后续分支仍可绑定。表范围无法绑定时，通用结果覆盖剩余分支。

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

使用 `descriptions_only: true` 可沿用通用分析的范围和数值，并为具备世界依赖且操作匹配的路径补充条件文案。纯说明分支的 `world_conditions` 使用普通文案。内置 Relics 说明按目标 ID、Codec 类型和已识别的列表操作匹配。 [Relics 清空说明](../../neoforge/src/main/resources/data/unsuspiciousblock/unsuspiciousblock/loot_modifier_rules/relics_greed_loot.json)
