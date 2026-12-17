# 战利品规则数据包

考古笔记在资源重载时读取数据声明。声明为目录补充条件说明、条件概率/表域语义、修改器模型、候选物品与自然生成地预设，实际掉落仍由生效战利品表和 Loader 执行。

同一目标按数据包加载顺序决定覆盖。双端节点契约与 NeoForge 的类型模板、修改器声明在同包内还支持 `priority` 比较（默认 `0`）；最高优先级存在冲突时跳过该目标声明并记录告警。修改后执行 `/reload`。

## 自定义条件说明

Fabric 和 NeoForge 共用 `data/<namespace>/unsuspiciousblock/loot_condition_descriptions/<path>.json`，目标为已注册的 `LootItemCondition` 类型。Java 描述器与平台 SPI 条件提供方优先于数据包声明。v1、v2 沿用原有说明与字段解释。v3 允许分别声明表域、残余条件、显示和配置。平台模型及 SPI 自带的说明优先。

```json
{
  "schema_version": 2,
  "condition_type": "example:configured_table_chance",
  "category": "world_fact",
  "label_key": "example.condition.configured_table_chance",
  "field_bindings": [
    {"arg_index": 0, "codec_path": "$.table", "format": "literal"}
  ],
  "table_id_from_codec": "$.table",
  "config_binding": {
    "mod_id": "example",
    "config_type": "SERVER",
    "path": "loot.extra_chance",
    "default": 0.25
  }
}
```

- **基础展示字段（v1 / v2）**：
  - `category` 接受 `world_fact` 和 `custom`，前者将数值缺口归为世界事实。
  - `label_key` 指向资源包翻译键；`field_bindings` 可省略，按从 `0` 连续编号的 `arg_index` 从条件 Codec 输出读取字符串、数字或布尔字面量（支持 `$.field.child` 与显式数组展开 `$.entries[].id`）。绑定失败时回退通用条件说明并在高级提示显示条件 ID。
- **领域语义扩展（v2）**：
  - `chance_from_codec`：填写 Codec 路径字符串（或 `{"codec_path": "..."}`），读取 0 到 1 的数值概率生成精确触发（与 `config_binding` 互斥）。
  - `table_id_from_codec` / `table_prefix_from_codec`：从条件 Codec 输出收窄适用表域（精确表 ID 或表路径前缀）。
  - `config_binding`：通过 NeoForge 官方 `ModConfigs` / `ModConfigSpec` 只读读取配置值，字段包含 `mod_id`、`config_type`（`COMMON`、`SERVER`、`CLIENT`、`STARTUP`）、`path`（点分字符串或路径段数组）、可选 `invert`（布尔，取补概率）与可选 `default`（数值或布尔），并自动生成 `DynamicStateToken` 参与缓存指纹与配置热刷新。

### v3 静态语义

示例按条件实际所在的表限定作用范围，同时保留表内未知的天气依赖。

```json
{
  "schema_version": 3,
  "condition_type": "example:rain_in_table",
  "necessary_scope": {"scope_basis": "physical_table", "table_id_from_codec": "$.table"},
  "display": {"category": "world_fact", "label_key": "example.condition.rain"},
  "residual": {"kind": "unknown"}
}
```

- `necessary_scope` 可省略，表示所有表。声明时必须包含 `table_id_from_codec` 或 `table_prefix_from_codec`，同时出现取交集。路径字符串读取唯一合法表 ID 或路径前缀。
- 声明表域时必须填写 `scope_basis`。`physical_table` 指声明所在的生效表，`root_entry` 指此次调用的入口表，`query_id` 按原生上下文查询。原始子表可以继承父上下文。NeoForge 的引擎占位 ID 是可比对的实际值，缺失的入口或未绑定的查询保留未知。
- `display` 复用 v1 的 `category`、`label_key` 和可选 `field_bindings`。`config_binding` 复用 v2 只读配置绑定，和 `independent_chance` 互斥。支持该配置源的平台跟踪状态依赖，读取失败时保留必要表域和未知残余。
- `residual` 可省略，单独给出表域时域内保留未知。填写时指定 `kind`。`pure_scope` 要求有表域且域内恒真。`unknown` 保留域内未知，取反仍未知。`independent_chance` 要求在 residual 内另填 `chance_from_codec` 路径，例如 `$.chance`。路径必须读出唯一有限数值，范围为闭区间 [0, 1]。独立性由作者确认，判定次数遵循原调用位置。
- 多值、缺字段或概率字符串（例如 `"0.25"`）使该实例降为未知，保留其余可证的必要域。重复或未知字段、非法版本、空域对象以及同包同目标冲突使目标声明失效。各区段只接受声明字段，执行信任由服务端单独控制。
- 各版本按包序整份覆盖。同资源 ID 仅能看到生效资源。删除高位包后重载恢复低位包。v2 仅声明表域时仍解释为纯表匹配。v1 与 v2 继续使用原格式。

### 服务端兼容检查

在本地服务器控制台执行 `/usb journal catalog conditions report` 或 `/usb journal catalog conditions preview`，可追加 `table <id>` 或 `type <id>`。查看 `config/unsuspiciousblock/conditions/` 中的 JSON。preview 只读列出迁移动作和字段路径，替换 v2 时须核对说明、表域基准与配置依赖。先核对 `truncated` 及过滤范围，再按 table、position、type 比较重载前后的行，digest 变化表示实例内容变化。按 declarations 中的 target 查包序与可见来源。试探结果按物理表与位点关联，`address`、`query`、`querySource`、`generation` 区分不同调用。检查 `status`、`hits` 与 `draws`，配置和原始参数值留在服务器内存中。

## 自定义条目与函数

Fabric 与 NeoForge 从 `data/<namespace>/unsuspiciousblock/loot_node_contracts/<path>.json` 读取类型契约。同一 `(kind, type)` 选择一个完整文件。下例将第三方函数解释为一次原始子表调用，沿用当前上下文。

```json
{
  "schema_version": 1,
  "kind": "function",
  "type": "example:replace_stack",
  "operator": "invoke_table",
  "table_from_codec": "$.loot_table",
  "call_kind": "replace_first_stack",
  "context": "inherit"
}
```

| kind | operator | 所需字段与效果 |
| --- | --- | --- |
| entry | candidate_items | `items_from_codec` 读取物品 ID 集合。仅补充开放候选，保留未知票数与概率，默认不计完成度。 |
| entry | invoke_table | `table_from_codec` 读取唯一表 ID，`call_kind: native_raw`，`context: inherit`。要求具有原版单条目权重的容器。 |
| function | invoke_table | 使用上例字段。子表为空时保留原栈，多栈取首栈。[Artifacts 声明](../../common/src/main/resources/data/unsuspiciousblock/unsuspiciousblock/loot_node_contracts/artifacts_replace_with_loot_table.json) |
| function | preserve_identity | 用于已确认保持物品身份与签名组件的函数。 |
| function | set_count | `count_from_codec` 读常数，或同时用 `min_from_codec`、`max_from_codec` 读均匀整数区间，端点均含。 |
| function | opaque_identity | 标记未知的身份改写。保留参考信息，原身份不凭这条路径参与完成度。 |

类型使用注册 ID。字段路径从该节点的 Codec 对象根开始。文件允许可选 `priority`，按算子校验字段。绑定失败的实例按未知处理，服务端按本代类型和原因合并告警。声明只参与分析，不授权执行第三方函数。

### 导出生效表与待审草稿

在服务端执行 `/usb journal catalog explain table <id>`，读取 `config/unsuspiciousblock/explain/` 下的 JSON。`effective_table` 给出生效结构、编码状态和可见包序。缺少回调归属时标记 `unattributed`。`ordered_modifier` 展示 NeoForge 活跃顺序、绑定选择和淘汰原因，或 Fabric 平台规则。`post_generation` 以 `not_observed` 表示缺少后处理观察。已发布基准的 `measurements` 可用于核对概率证据、移除来源和完成资格。

追加 `export-draft` 生成带 `_review_required` 的条目与函数草稿。对照位置、字段形状和模组公开契约，确认算子、填写实际路径并移除辅助字段，再将审定的声明单独放入数据包。导出目录与资源加载目录相互独立。

## NeoForge 修改器类型模板

将类型级模板放在 `data/<namespace>/unsuspiciousblock/loot_modifier_types/<path>.json`（`schema_version: 1`）。模板按已注册的 GLM Codec 类型 `modifier_type` 匹配，可复用于同类型的全部实例。顶层 `mod_version_range` 使用 Maven 区间语法，作用于 `modifier_type` 所属模组。

```json
{
  "schema_version": 1,
  "modifier_type": "artifacts:roll_loot_table",
  "mod_version_range": "[13.0.0,14.0.0)",
  "contract": {
    "required_fields": {
      "$.lootTable": "resource_location"
    },
    "optional_fields": {
      "$.replace": {"type": "boolean", "default": false}
    }
  },
  "cases": [
    {
      "when": {"codec_path": "$.replace", "equals": true},
      "effect": {
        "kind": "invoke_table",
        "table_from_codec": "$.lootTable",
        "merge_mode": "replace_if_nonempty",
        "call_kind": "modifier_raw"
      }
    },
    {
      "when": {"codec_path": "$.replace", "equals": false},
      "effect": {
        "kind": "invoke_table",
        "table_from_codec": "$.lootTable",
        "merge_mode": "append",
        "call_kind": "modifier_raw"
      }
    }
  ]
}
```

- **`contract`**：校验当前实例的 Codec JSON 契约。`required_fields` 映射 `codec_path -> field_type`，支持 `resource_location`、`boolean`、`number`、`string`、`item_stack_or_id`、`id_list`、`item_list`、`object`、`array`；`optional_fields` 映射 `codec_path -> {"type": ..., "default": ...}`，缺省时按路径前缀顺序写入默认值并校验类型（不含数组通配 `[]`）。
- **`cases`**：按顺序匹配首个命中的分支。可选 `when` 接受单个谓词对象或谓词数组（全匹配），每条谓词包含 `codec_path` 与唯一比较算子（`exists`、`equals`、`in`、`gt`、`gte`、`lt`、`lte`）；`effect` 通过 `kind` 指定领域效果。
- 内置示例：[Artifacts 子表模板](../../neoforge/src/main/resources/data/unsuspiciousblock/unsuspiciousblock/loot_modifier_types/artifacts_roll_loot_table.json) · [Moonlight 追加物品模板](../../neoforge/src/main/resources/data/unsuspiciousblock/unsuspiciousblock/loot_modifier_types/moonlight_add_item.json)。

模板顶层接受 `schema_version`、`modifier_type`、`contract`、非空 `cases`，可选 `priority` 与 `mod_version_range`。每个 case 只接受 `when` 和必填的 `effect`。重载时校验全部 case 和默认值，绑定时才读取实际 Codec 字段。模板提供的开放候选默认不计完成度。

### 共享效果语法

模板与实例均使用 `effect` 对象。下表列出 `kind` 以外允许的字段。字面量物品源写成 `items` 数组，成员是物品 ID 或原版物品栈。动态单栈用 `stack_from_codec`，动态列表用 `items_from_codec`，每次只选一种来源。

| kind | 字段与语义 |
|---|---|
| `no_op`、`clear` | 无其他字段，分别保留或清空列表。 |
| `append_items`、`replace_all` | 必填物品源，可选 `split_stacks` 按最大栈容量拆分。 |
| `remove_item` | `item` 或 `item_from_codec` 二选一。 |
| `opaque_append`、`opaque_replace` | 可选物品源提供开放候选。可选非空 `output_namespaces` 数组限制新增产物，替换仍可清空输入。 |
| `weighted_select` | 必填非空 `choices`，每项含正数 `weight`、物品源、可选 `conditions` 与 `split_stacks`。空产物用 `items: []`。可选 `merge_mode` 为 `append`（默认）或 `replace_always`。 |
| `invoke_table` | `table` 或 `table_from_codec` 二选一。必填 `call_kind`，可用 `modifier_raw`、`modifier_split_raw`、`modifier_fresh_raw` 或 `modifier_full`。仅 fresh 调用可指定 `fresh_context: "unbound"`。合并方式另支持 `replace_if_nonempty`。 |

## NeoForge 修改器实例声明

将实例声明放在 `data/<namespace>/unsuspiciousblock/loot_modifier_rules/<path>.json`（当前唯一版本 `schema_version: 6`）。填写实际启用的 `target_modifier`，可选声明 `target_modifier_type`、`priority`、`mod_version`（精确版本）或 `mod_version_range`（Maven 区间）。

服务器跳过 v5 文件并在日志中给出迁移提示。迁移时将扁平效果或 `operation` 收入 `effect`，追加统一用 `append_items`，列表路径统一用 `items_from_codec`，单选项的单件产物也写成 `items` 数组。开放产物用对应的 `opaque_append` 或 `opaque_replace`。按表区分的追加和替换分别列出目标表与独立分支。首个命中路由需显式声明互斥条件，地点种子判断由提供方建模。

解析器在各层均执行**严格字段白名单校验**，未允许字段会在加载期携带文件、修改器与区段位置报错，避免配置被静默忽略。每份声明通过 `mode` 选择 `standalone` 或 `overlay` 两种互不混用的形态。

### 独立声明 (`mode: "standalone"`)

当内置直读、SPI 与类型模板均未绑定目标修改器时，由 `standalone` 完整定义该修改器的领域语义。

| 字段 | 语义 |
|---|---|
| `tables` | 顶层默认表选择器，支持 `{"unrestricted": true}`、`{"prefix": "..."}`、`{"ids": [...]}` 或 `{"from_codec_id_list": "$.path"}`，省略时默认不限表域。 |
| `branch_model` | `sequential`（默认，顺序执行）或 `exclusive`（互斥单选）。 |
| `no_op_mass` | 仅在 `branch_model: "exclusive"` 时允许，声明互斥分布中的无动作概率质量。 |
| 上下文需求 | 顶层和分支均用 `context_requirements` 对象，字段有 `requires_entity`、`entity_role`（`this_entity` 或 `attacking_entity`）、`requires_origin`、`requires_player`、`player_role`（`this_entity`、`attacking_entity`、`this_then_attacking`）、`requires_block_state`、`requires_tool`。 |
| `branches` | 至少包含一项，按 JSON 顺序绑定；每项具备文件内唯一的 `id`。 |
| `branches[].tables` / `conditions` / `location_structures` | 分支级表域、原版/自定义条件数组与结构限定（`ids` 或 `from_codec_id_list` + 可选 `when_absent`，支持 `#namespace:tag`）。 |
| `branches[].probability` | 省略且无未完结假设时默认确定触发（`1.0`）。`mode` 支持：`exact`（必填 `chance`）、`upper_bound`（必填 `upper_bound` 或 `upper_bound_from_codec`）与 `world_fact`（可选 `upper_bound` / `upper_bound_from_codec`）。 |
| `branches[].effect` | 必填对象，见[共享效果语法](#共享效果语法)。 |
| `branches[].world_conditions` / `assumption` / `necessary_equipped_item` / `completes_trigger` | 声明玩家可读说明与场景假设。`world_conditions[]` 允许 `key`、`assumption`（布尔）与 `threshold_from_codec`；`assumption` 绑定单个场景前提，可选配 `completes_trigger` 与 `necessary_equipped_item`（`provider: "curios"`、`item`、`player` 角色）。 |
| `branches[].counts_for_completion` | 默认 `true`；设为 `false` 后物品仍可展示、搜索、解锁与记日志，但该路径自身不计入收集完成度。 |
| `candidates` | 可选的开放候选补充组（仅 `sequential` 允许），字段见下文「开放候选」。 |

```json
{
  "schema_version": 6,
  "mode": "standalone",
  "target_modifier": "example:treasure",
  "target_modifier_type": "example:treasure",
  "branches": [
    {
      "id": "chest_treasures",
      "tables": {"ids": ["minecraft:chests/ancient_city"]},
      "probability": {"mode": "exact", "chance": 0.2},
      "effect": {
        "kind": "weighted_select",
        "choices": [
          {"items": ["minecraft:amethyst_shard"], "weight": 2},
          {"items": ["minecraft:echo_shard"], "weight": 1}
        ]
      }
    }
  ]
}
```

### 叠加声明 (`mode: "overlay"`)

`overlay` 叠加在已有基础领域规则（内置、SPI、类型模板或 Tier 4 回退）之上，不重写修改器的核心效果，并在规则来源 `RuleProvenance` 中追加叠加文件路径以保留完整审计链。

顶层白名单仅允许：`schema_version`、`mode`、`priority`、`target_modifier`、`target_modifier_type`、`mod_version` / `mod_version_range`、`condition_bindings`、`candidates`、`assumption`、`necessary_equipped_item` 与 `world_conditions`。

- **`condition_bindings`（替换未解析外层条件）**：每项允许字段为可选 `id`、必填 `condition_type`、可选 `matches`（与目标条件的规范化 Codec JSON 做结构比对）、可选 `match_index`（当存在多个相同的未解析条件时按 0 起始序位消歧），以及 `predicate` / `predicate_from_codec` 二选一。谓词支持原版条件与 `unsuspiciousblock:loot_world`（通过 `predicate`、`entity` 与 `truncate_origin` 区分实体世界与掉落上下文世界）。 [条件定义](../../common/src/main/java/com/meteorite/unsuspiciousblock/core/loottable/condition/LootWorldCondition.java) · [叠加示例](../../tools/probes/loot_injection/glm-fallback/data/usb_loot_probe/unsuspiciousblock/loot_modifier_rules/bindings.json)
- **叠加注释与假设**：顶层 `assumption` / `necessary_equipped_item` / `world_conditions` 附加到基础规则的全部适用分支上。

### 开放候选 (`candidates`)

`standalone` 与 `overlay` 均可通过 `candidates` 为产物名单开放的路径补充已知候选物品；候选沿用活跃规则的作用范围与概率证据。

```json
{
  "schema_version": 6,
  "mode": "overlay",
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
| `id` | 同一声明内唯一。候选绑定错误按整份声明报告。 |
| `tables` | 表选择器，支持 `unrestricted`、`prefix`、`ids` 或 `from_codec_id_list`。 |
| `items` | 非空数组，成员为物品 ID 或 `#namespace:tag` 物品标签。 |
| `conditions` | 可选条件列表，随对应候选获取路径展示与参与场景过滤。 |
| `counts_for_completion` | 默认 `false`。设为 `true` 时，条件可读的候选路径计入完成度。 |
| 注释与假设字段 | 可选 `assumption`、`necessary_equipped_item`、`world_conditions`。 |

## NeoForge 公开 Java SPI 与诊断草案

当第三方修改器或条件依赖未出现在 Codec JSON 中的公开 Java API 或动态配置状态时，可通过公开 SPI 接入：

- 实现 [`LootModifierSemanticsProvider`](../../neoforge/src/main/java/com/meteorite/unsuspiciousblock/platform/loot/spi/LootModifierSemanticsProvider.java) 绑定 GLM Codec 类型，或实现 [`LootConditionSemanticsProvider`](../../neoforge/src/main/java/com/meteorite/unsuspiciousblock/platform/loot/spi/LootConditionSemanticsProvider.java) 绑定 `LootItemConditionType`。经 [`LootSemanticsRegistry`](../../neoforge/src/main/java/com/meteorite/unsuspiciousblock/platform/loot/spi/LootSemanticsRegistry.java) 显式注册或通过 `META-INF/services/` 暴露。显式注册优先，注册结果按资源代冻结。可验证的动态依赖通过 `DynamicStateToken` 纳入缓存指纹与增量核验。通过 `ConditionSampling` 声明确认可隔离、有界的条件调用及其额外输入。
- **运行期画像与离线草案导出**：管理员可通过 `/usb journal catalog glm profile <start|stop|clear|status>` 采集真实掉落中的 GLM 行为摘要，用 `/usb journal catalog glm inspect <table_or_modifier>` 按需编码并检查各槽位的基础规则、叠加、个人态绑定与诊断原因，并用 `/usb journal catalog glm export-draft <modifier_or_type>` 导出待审校的类型模板或 v6 实例草案至 `config/unsuspiciousblock/glm_drafts/`。草案携带 `_review_required: true` 标记且绝不被模组自动加载，经人工校验删去审校字段并迁入数据包目录后通过 `/reload` 生效。

仅对已信任的条件提供方开放额外试探。服务端游戏目录的 `config/unsuspiciousblock/condition-trust.json` 使用数字 `schema_version` 1 和 `allow` 数组。每项以 `condition_type`、`source_id`、`semantic_version` 三个字符串精确匹配提供方。缺省、格式错误或空名单均关闭条件试探。修改后重载资源。此文件由服务器运营者维护，数据包无法授予权限。

`deniesSampling` 可按实例拒绝。`sampling` 返回空值表示无契约。有效的 ConditionSampling 必须声明额外参数、查询表与幸运依赖，保证独立、有界、无副作用。组合及引用逐叶准入。条件契约不授予 GLM 回放权限。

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
