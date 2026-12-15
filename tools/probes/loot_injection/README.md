# 战利品数据流探针

用发布 JAR 在独立 NeoForge 世界核对生效规则、抽取结果、概率和配置变动。需要客户端观察时，用现有探针运行器打开考古笔记并采集截图。需要性能对照时，用相同的命令和输入分别运行两份产物。

模块入口为 `tools/probes/run.py loot-injection`，复用共用运行器提供的发布物校验、会话隔离和进程生命周期。Python 装配输入、编排观测和执行断言。`observe.js` 读取生效的表、有序 GLM、调用位点及服务端概率，客户端复用笔记观测脚本。夹具 JAR 中的 mcfunction 执行实际 `/loot`，由 JS 采集掉落实体，供 `worldDraws` 核对。

## 启动

查看仓内断言场景时可直接运行纯静态预览。省略 `--scenario` 会列出全部命名场景。预览只读取输入并向标准输出写 JSON，跳过环境连接、Gradle、会话创建和游戏启动。`--scenario` 可重复，多个具名场景在同一批次内串行执行并共享只读准备材料（launch、bridge、fixture），每个场景仍使用独立进程、世界、模组副本、缓存与结果目录；输入变化或缓存键不命中时自动回退独立准备。独立子命令（如 `fabric-nodes`、`hosts` 和 `observation`）使用各自的入口。

```powershell
python tools/probes/run.py loot-injection --plan --scenario negated-ability
python tools/probes/run.py loot-injection --plan --scenario deepening --scenario collection-weights --scenario negated-ability
python tools/probes/run.py loot-injection --plan --scenario condition-compat --compatibility-live-only
python tools/probes/run.py loot-injection --plan --fixture --expect tools/probes/loot_injection/joint-input.json
```

`--scenario` 按断言文件名去掉扩展名选择场景，自动装配仓内夹具、数据包、收录规则、默认语言和重建选项。`--expect` 使用显式参数。两种入口共用装配与断言。预览中的 `requiredMods` 列出需要自行提供的模组，`missingInputs` 提示缺少的参数。模组清单需自行核对版本与依赖。`evolution-ui` 需要用 `--probability-cache` 指定同输入的热缓存。

实机执行前准备 `build/probes/artifact.json` 和[本地探针配置](../../../docs/guides/probes.md#2-环境准备与快速校验)。以下命令启动双端核对联合概率与 UI。

```powershell
python tools/probes/run.py loot-injection --background --scenario joint-input
```

会话的 `plan.json` 保存源断言摘要、夹具模式、启动包与阶段变化。`inputOrder` 表示输入顺序。模板底表在复制到隔离世界时展开，`pli` 仅补充目录包中缺失的调用入口。`manifest.json` 的 `scenarioInputs` 记录部署文件和配置摘要。普通场景从 `result.json` 的 `snapshot.packs` 和 `activeOrder` 查看实际激活包和 GLM 顺序，兼容专项按阶段记录。分页观测校验目录代次、修订、哈希和启用包，基准日志按代次和表索引。

条件兼容验收使用 `loot-injection --scenario condition-compat`。运行器在同一个全新专服世界依次采集初始目录、导出报告与预览、加载覆盖包、撤销覆盖并核对独立确认批。`result.json` 按阶段保存动作、计数窗口、断言和报告路径。阶段清单管理数据包与重载，运行时省略 `--datapack` 和 `--rebuild-tables`。 实机验收可附 `--compatibility-live-only`，保留原有真实初始目录、原生抽取、报告、覆盖和撤销断言；反射驱动的计数器组件诊断单列在 `excludedPhases`，不计入端到端覆盖。专服未连接真实玩家时，玩家场景发布标为未覆盖，不提交无法发布的 FakePlayer 请求；报告和重载仍按正式路径检查。

默认从 `.local/probes.json` 读取配置，从 `build/probes/artifact.json` 读取宿主产物。会话输出遵循[运行目录与证据](../../../docs/guides/probes.md#运行目录与证据)。用多个 `--mod` 或 `--mods-dir` 装载附加模组。用 `--include-table` 将表加入隔离世界的目录。使用 `--world` 与 `--server-config` 显式指定复制源。`manifest.json` 记录输入路径、NeoForge 启动参数和模组摘要。

用 `--installed-server` 选择官方安装器准备的 NeoForge 服务端。探针复用安装的 `libraries` 和启动参数，世界和配置写入隔离会话。需要 UI 断言时，开发运行器启动同版本客户端并连接该服务端。`--neoforge` 可按本次会话覆盖版本（不可低于根 `gradle.properties` 中的宿主版本，例如 `21.1.233` 以上版本）。`--offline` 使用 Gradle 本地缓存，`--language zh_cn` 指定客户端语言。大型整合包可用 `--heap-gib` 固定配对试验的 JVM 最大堆。

### 调用与观测

```powershell
python tools/probes/run.py loot-injection observation --background --artifact build/probes/artifact.json
```

探针在一个世界中布置关联战利品表。右键打开原版宝箱，使用考古笔记检索和切换实际入口。服务端用同批种子抽取各入口，以原版结果和数据包声明推导的概率校验联合入口、外层函数及归并后的物品卡。客户端采集附魔书的获取路径，以及山羊角和谜之炖菜的 Tooltip。资源重载后读取 NeoForge 的实际 GLM 顺序和原始观测失配日志。通过场景控件提交幸运值后，在同世界重启并核对恢复值与磁盘命中。

`observation-mods` 使用 `--better-archeology` 和多个 `--mod` 指定本地真实模组 JAR。它打开 Better Archeology 宝箱，对照原始剑表、羊角与 Artifacts 生效的废墟规则。宝箱的宿主声明与开箱布景写入隔离世界，模组原始战利品表直接由游戏加载。

加入 `--relics` 和 Relics 的运行依赖时，同一宝箱用于核对 Curios 装备、Greed 指标和原生抽取。`--restore-scenes` 通过笔记提交埋藏宝藏及远古城的场景，在同一次世界重启中验证恢复。

两个命令各产生一份 `result.json`、真实客户端 PNG 和服务端日志。`observation` 还生成 `observation-*-server.json`，按首次计算、重载和重启记录诊断。

### 断言场景

| 断言文件 | 使用 `--expect` 时的附加输入 | 观察 |
| --- | --- | --- |
| `fixture.json` | `--fixture` | 加载期列表变化、opaque fallback、外部 Mixin 共存、活跃顺序与真实抽取 |
| `joint-input.json` | `--fixture` | 同边际不同联合分布、前序列表与上下文参数条件、子表非空替换、调用位点、真实 `/loot` 抽取及考古笔记显示 |
| `random-paths.json` | `--fixture` | 共享与独立随机门槛、局部未知及后置追加、参数缺席与角色、表范围、辅助方法内固定种子选择、真实 `/loot` 与概率卡片 |
| `deepening.json` | `--fixture --rebuild-tables` | Schema v5 声明范围、重复具名子表调用、生效集合更新和资源代刷新 |
| `collection-weights.json` | `--fixture --rebuild-tables --datapack tools/probes/loot_injection/collection-weights` | Schema v5 自包含声明、候选开放范围、表域交集和完成度资格 |
| `resilience.json` | `--fixture --datapack tools/probes/loot_injection/resilience` | 未知修改器隔离、默认天气下的条件替换及真实掉落、未知来源组的首格与下钻 |
| `scoped-unknown.json` | `--fixture --datapack tools/probes/loot_injection/scoped-unknown` | 表范围、缺失工具关闭原生门控、可达的未知列表变换、固定种子真实掉落 |
| `negated-ability.json` | `--fixture --rebuild-tables --datapack tools/probes/loot_injection/negated-ability` | 对照工具能力正反条件在外层、分支和加权选项的场景收集、目录路径、概率与固定种子掉落。独立上下文子表核对工具未绑定时的证据。`baselineRun` 按代次记录基准重算和缓存查询，传入 `--probability-cache <loot_cache 目录>` 可核对已有缓存 |
| `glm-fallback.json` | `--fixture --datapack tools/probes/loot_injection/glm-fallback --include-table usb_loot_probe:chests/glm_fallback` | 同一张表的通用解析、数据包条件、抽样和未知。对照真实开箱、批量开奖及笔记首屏 |
| `relics-frequency.json` | Relics、Curios、OctoLib、Architectury | 远古城市开箱与角色缺席对照。比较实际掉落频率、给定场景下的概率及客户端卡片 |
| `projected-sampling.json` | `--fixture --datapack tools/probes/loot_injection/projected-sampling --include-table usb_loot_probe:extra/apple` | 预算耗尽后补算独立物品和子表入口，保留可能受追加影响的候选证据 |
| `probability-cutover.json` | `--fixture`、Archaion 和 AAA Particles | 解锁前状态与请求权限、全精确及空表零抽样、局部抽样、幸运次数分布、真实抽取和客户端卡片 |
| `archaion.json` | Archaion 及 AAA Particles | 真实第三方 GLM 的有效定义、raw 子表和地图区间 |
| `artifacts.json` | Artifacts、Curios、`--datapack tools/probes/loot_injection/ordered-probability` | 非空替换、追加、循环引用、关闭饰品掉落后的概率 |
| `artifacts-ui.json` | Artifacts、Curios、`--language zh_cn` | 真实客户端同步、概率卡片文案和截图 |
| `relics-artifacts-ui.json` | Relics、Artifacts、Curios、OctoLib、Architectury、`--language zh_cn` | 埋藏宝藏的参考值、遗物候选和单一物品签名、来源组顺序及下钻 |
| `item-identity.json` | `--datapack tools/probes/loot_injection/item-identity --include-table usb_loot_probe:archaeology/item_identity` | 两个独立的 50% 掉落池各产一种命名变体，目录只收录一个签名，概率为 75% |
| `direct-items.json` | Nautec、GeckoLib、Curios、Flame Chase Artifacts、`--datapack tools/probes/loot_injection/independent-drops` | 二次条件判定、容器组件、同签名逐件抽签 |
| `evolution.json` | `--fixture --datapack tools/probes/loot_injection/evolution` | 移除和恢复规则、掉落与解释 |
| `evolution-binding.json` | `--fixture --datapack tools/probes/loot_injection/evolution-binding` | 绑定与稀疏输入 |
| `evolution-ui.json` | 同 `evolution.json`，另加 `--probability-cache` | 基准缓存读回及客户端卡片 |
| `resilience-blackbox.json` | `--fixture` | 黑箱试抽、重启与重载 |
| `condition-compat.json` | `--fixture` | 条件准入、覆盖与撤销 |
| `pack-check.json` | 同口径整包模组、配置和世界副本 | 队列收敛，以及远古城、冷水废墟和沙漠水井各自的规则与概率 |

专项清单的 `fixtureDatapackGlms` 使用数据包自带的 GLM 清单，夹具 JAR 仍加载真实 Codec 和游戏资源，但不再同时启用共享 GLM；默认夹具的加载行为不变。对顺序敏感的专项可以声明 `loaderOrderedRules` 和 `loaderOrderedDraws`：只用 Loader 活跃顺序装配独立声明的精确预期，不重排实际掉落，也不放宽规则成员或掉落数量。

断言 JSON 用 `tables` 声明待观察的表及预期字段。每个表会校验调用位点身份唯一且带有位置。规则断言读取 `RuleProvenance`、表域、分支效果与 `MODIFIER_FULL` 等调用方式。`orderedTables` 可按 Loader 活跃顺序选用事先编写的对照结果。`draws` 通过 loot API 按固定种子获取返回列表，`worldDraws` 经 mcfunction 执行服务端 `/loot` 并读取真实掉落实体。`configuration` 可替换隔离配置或更新夹具实例的集合，对照下一代次的规则、概率和缓存摘要。`client` 启用客户端观察。`search` 定位考古页并截图，`gridSources` 核对活动网格上以 0 为起点的实际格位，以及点击来源组能否进入成员页。

`drawSamples` 用固定种子序列调用原生抽取，并按完整最终掉落列表计数。断言输入给出每种列表的允许频数，配置变更条目也可带这项检查。

`frequency` 在服务端布置箱子并通过原生箱子展开核对宿主接线。玩家在安全位置等待布景和群系定位，再进入已确认的采样落点。用独立种子调用游戏抽取接口，按每轮最终列表统计物品和来源组是否出现。比较发布值与实测频率。同一张表写入 `client` 时还会检查客户端卡片。仅核对宿主和服务端概率时填写空的 `client` 对象以启动开箱玩家。可以重载隔离数据包，对照变化后的表摘要和实际掉落。

同输入对照时，`--record-draws` 采集观察表的固定种子掉落，`--probability-cache` 将旧缓存复制到隔离世界，`--rebuild-tables` 分别检查数据包重载和手动目录重建后的表断言。结果包含各表的目录哈希及代次。

Archaion 用例可加 `--native-map tools/probes/loot_injection/archaion-map.json`。此用例使用全新普通世界，保存概率重建后的地图文件列表，再用固定种子的真实箱子确认探索地图可以生成并入档。

指定 `--structure-facts minecraft:desert_pyramid` 可在全新普通世界定位真实结构，核对已加载部件的命中与缺席，并用隔离引用验证缺失起始区块时的返回值和加载状态。

`python tools/probes/run.py loot-injection hosts --lootr $lootrJar` 启动双端，在同一个世界核对钓鱼场景回包、真实抽取和 Lootr 开箱记账。

`python tools/probes/run.py loot-injection relics-unified --background --artifact build/probes/artifact.json --language zh_cn --mod <relics/curios/octolib/architectury>` 在单次共享双端会话内串行覆盖真实开箱解锁、原生抽取对照、村庄制图师箱互斥群系单选与伪造输入拒收、跨维度硬约束置灰禁用、关闭模组与取消玩家触发退场、多原版结构箱自然生成地摘要、非常规群系 `/fillbiome` 同步自身回退，以及目录重建期间的 Spark 性能剖析。

## 性能

额外指定 `--mod $sparkJar --spark-seconds 35`。探针在受控实体开始推进后发起目录重建，等待代次更新和工作队列收敛，保存 TPS、MSPT、实体与服务器 tick 和 spark 文件。spark 配置已启用后台启动采样时，`--spark-cold` 会在初始队列收敛后另存启动采样。用相同的安装、模组、世界、配置和采样时长做产物前后对照。使用本地 spark 产物解析调用栈和采样窗口。

```powershell
java -cp $sparkJar tools/probes/loot_injection/SparkProfileSummary.java $profile 'Server thread' LootProbabilitySimulation ArchaeologyJournalServerCatalog
```

原始观察保存在 `result.json`、`server-process-*.log` 和当次会话的 spark 目录。客户端探针的截图路径记录在 `result.json`。
