# 战利品数据流探针

用发布 JAR 在独立 NeoForge 世界核对生效规则、抽取结果、概率和配置变动。需要客户端观察时，用现有探针运行器打开考古笔记并采集截图。需要性能对照时，用相同的命令和输入分别运行两份产物。

模块从 `tools/probes/run.py loot-injection` 进入。Python 装配输入、编排观测和执行断言；`observe.js` 读取生效的表、有序 GLM、调用位点及服务端概率。夹具 JAR 中的 mcfunction 执行实际 `/loot`，由 JS 采集掉落实体供 `worldDraws` 核对。脚本声明、重装与进程回收遵循[会话生命周期](../README.md#运行拓扑与证据)。

## 启动

先按[探针使用指南](../../../docs/guides/probes.md)核对当轮授权。`--plan` 静态展开输入，输出 JSON，不连接环境、创建会话或启动游戏。未指定 `--scenario` 或 `--expect` 时预览全部具名场景。重复指定同名场景在预览和执行前都会被拒绝。

```powershell
python tools/probes/run.py loot-injection --plan --scenario semantic-matrix
python tools/probes/run.py loot-injection --plan --scenario deepening --scenario semantic-matrix --scenario negated-ability
python tools/probes/run.py loot-injection --plan --scenario condition-compat
python tools/probes/run.py loot-injection --plan --fixture --expect tools/probes/loot_injection/scenarios/joint-input.json
```

[`scenarios/`](scenarios/) 中的 JSON 以文件名作为场景 ID。[场景格式](scenario.schema.json) 定义顶层观察字段和 `launch` 选项。静态门禁按具名场景的计划展开夹具、表、脚本和依赖。观察面内部的预期字段由对应断言解释。

`--scenario` 使用文件中的 `launch` 装配夹具、数据包、收录规则、默认语言和重建选项。`--expect` 读取观察期望，启动材料使用显式参数。预览中的 `requiredMods` 列出需要自行提供的模组，`missingInputs` 提示缺少的参数。模组清单需自行核对版本与依赖。`evolution-ui` 需要用 `--probability-cache` 指定同输入的热缓存。

实机执行前按[环境准备](../../../docs/guides/probes.md#2-环境准备与快速校验)配置本地依赖。以下命令启动双端核对联合概率与 UI。

```powershell
python tools/probes/run.py loot-injection --background --scenario joint-input
```

会话的 `plan.json` 保存源断言摘要、夹具模式、启动包与阶段变化。`inputOrder` 表示输入顺序。模板底表在复制到隔离世界时展开，`pli` 仅补充目录包中缺失的调用入口。`manifest.json` 的 `scenarioInputs` 记录部署文件和配置摘要。普通场景从 `result.json` 的 `snapshot.packs` 和 `activeOrder` 查看实际激活包和 GLM 顺序，兼容专项按阶段记录。分页观测校验目录代次、修订、哈希和启用包，基准日志按代次和表索引。

条件兼容验收使用 `loot-injection --scenario condition-compat`。运行器在同一个全新专服世界依次采集初始目录、导出报告与预览、加载覆盖包并撤销覆盖（`initial`、`reports`、`overlay`、`restore` 四个真实运行阶段）。`result.json` 按阶段保留原始动作、计数窗口、断言和报告路径，由报告边界展开展示。专服未连接真实玩家时，玩家场景发布标为未覆盖（`blocked` / `not_covered`），不提交无法发布的 FakePlayer 请求，也不会把覆盖缺口误标成业务失败或工具崩溃。

默认从 `.local/probes.json` 读取配置，从 `build/probes/artifact.json` 读取宿主产物。用多个 `--mod` 或 `--mods-dir` 装载附加模组。用 `--include-table` 将表加入隔离世界的目录。使用 `--world` 与 `--server-config` 显式指定复制源。`manifest.json` 记录输入路径、NeoForge 启动参数和模组摘要。

用 `--installed-server` 选择官方安装器准备的 NeoForge 服务端。探针复用安装的 `libraries` 和启动参数，世界和配置写入隔离会话。需要 UI 断言时，开发运行器启动同版本客户端并连接该服务端。`--neoforge` 可按本次会话覆盖版本（不可低于根 `gradle.properties` 中的宿主版本，例如 `21.1.233` 以上版本）。`--offline` 使用 Gradle 本地缓存，`--language zh_cn` 指定客户端语言。大型整合包可用 `--heap-gib` 固定配对试验的 JVM 最大堆。

### 批次与子场景复核

多个不同 `--scenario` 在同一批次串行运行，共享只读启动材料、桥接和夹具，每项独占进程、世界、模组副本、缓存及结果目录。用 `--run-dir` 指定新目录。`fabric-nodes`、`hosts`、`relics-unified`、`observation` 和 `observation-mods` 通过 `loot-injection <子命令>` 独立运行。

[批次运行器](run.py)从初始化起原子更新 `batch.json`。索引记录执行状态、首发判定、清理与发布错误及相对链接，动作、检查和原件来自各场景的 `result.json`。子项退出码为 `2`、执行异常或中断时停止，保留当前项的错误，后续项标为 `skipped` 并保留原因。JUnit 对明确跳过的场景写入 `<skipped>`，对未生成完整终态的场景写入 `<error>`。

从批次根[离线复核](../../../docs/guides/probes.md#4-离线复核与写回)，按场景名进入子目录查原件。缺失、发布失败或与索引不符的子记录列为缺口。`review.childReviews` 列出经校验的子场景 `rejected` 和 `inconclusive` 分项，参与批次判断。批次写回只更新本级判断，保留子记录。

### 调用与观测

```powershell
python tools/probes/run.py loot-injection observation --background --artifact build/probes/artifact.json
```

探针在一个世界中布置关联战利品表。右键打开原版宝箱，使用考古笔记检索和切换实际入口。服务端用同批种子抽取各入口，以原版结果和数据包声明推导的概率校验联合入口、外层函数及归并后的物品卡。客户端采集附魔书的获取路径，以及山羊角和谜之炖菜的 Tooltip。资源重载后读取 NeoForge 的实际 GLM 顺序和原始观测失配日志。通过场景控件提交幸运值后，在同世界重启并核对恢复值与磁盘命中。

`observation-mods` 使用 `--better-archeology` 和多个 `--mod` 指定本地真实模组 JAR。它打开 Better Archeology 宝箱，对照原始剑表、羊角与 Artifacts 生效的废墟规则。宝箱的宿主声明与开箱布景写入隔离世界，模组原始战利品表直接由游戏加载。

加入 `--relics` 和 Relics 的运行依赖时，同一宝箱用于核对 Curios 装备、Greed 指标和原生抽取。`--restore-scenes` 通过笔记提交埋藏宝藏及远古城的场景，在同一次世界重启中验证恢复。

两个命令各产生一份 `result.json`、真实客户端 PNG 和服务端日志。`observation` 还生成 `observation-*-server.json`，按首次计算、重载和重启记录诊断。

### 断言场景

按风险选择已有覆盖。常规 GLM、规则推导和真实掉落可从 [semantic-matrix](scenarios/semantic-matrix.json) 入手，跨端笔记与联合分布见 [joint-input](scenarios/joint-input.json)，重载和恢复见 [condition-compat](scenarios/condition-compat.json)。用 `--plan` 获取完整场景清单、启动材料、外部依赖和待观察表。

专项清单的 `fixtureDatapackGlms` 使用数据包自带的 GLM 清单，夹具 JAR 仍加载真实 Codec 和游戏资源，但不再同时启用共享 GLM；默认夹具的加载行为不变。对顺序敏感的专项可以声明 `loaderOrderedRules` 和 `loaderOrderedDraws`：只用 Loader 活跃顺序装配独立声明的精确预期，不重排实际掉落，也不放宽规则成员或掉落数量。

断言 JSON 用 `tables` 声明待观察的表及预期字段。每个表会校验调用位点身份唯一且带有位置。规则断言读取 `RuleProvenance`、表域、分支效果与 `MODIFIER_FULL` 等调用方式。`orderedTables` 可按 Loader 活跃顺序选用事先编写的对照结果。`draws` 通过 loot API 按固定种子获取返回列表，`worldDraws` 经 mcfunction 执行服务端 `/loot` 并读取真实掉落实体。`configuration` 可替换隔离配置或更新夹具实例的集合，对照下一代次的规则、概率和缓存摘要。`client` 启用客户端观察。`search` 定位考古页并截图，`gridSources` 核对活动网格上以 0 为起点的实际格位，以及点击来源组能否进入成员页。

`drawSamples` 用固定种子序列调用原生抽取，并按完整最终掉落列表计数。断言输入给出每种列表的允许频数，配置变更条目也可带这项检查。

`frequency` 在服务端布置箱子并通过原生箱子展开核对宿主接线。玩家在安全位置等待布景和群系定位，再进入已确认的采样落点。用独立种子调用游戏抽取接口，按每轮最终列表统计物品和来源组是否出现。比较发布值与实测频率。同一张表写入 `client` 时还会检查客户端卡片。仅核对宿主和服务端概率时填写空的 `client` 对象以启动开箱玩家。可以重载隔离数据包，对照变化后的表摘要和实际掉落。

同输入对照时，`--record-draws` 采集观察表的固定种子掉落，`--probability-cache` 将旧缓存复制到隔离世界，`--rebuild-tables` 分别检查数据包重载和手动目录重建后的表断言。结果包含各表的目录哈希及代次。

探索地图专项可加 `--native-map tools/probes/loot_injection/archaion-map.json`。此用例使用全新普通世界，保存概率重建后的地图文件列表，再用固定种子的真实箱子确认探索地图可以生成并入档。

指定 `--structure-facts minecraft:desert_pyramid` 可在全新普通世界定位真实结构，核对已加载部件的命中与缺席，并用隔离引用验证缺失起始区块时的返回值和加载状态。

`python tools/probes/run.py loot-injection hosts --lootr $lootrJar` 启动双端，右键打开 Lootr 箱子并快捷取物。对照取前签名余量、取后空库存、同一玩家的库存身份和服务端背包新增金锭，再按来源日志核对实得与笔记解锁。容器和笔记分别留帧。

`python tools/probes/run.py loot-injection relics-unified --background --artifact build/probes/artifact.json --language zh_cn --mod <relics/curios/octolib/architectury>` 在隔离双端会话聚焦验收村庄制图师箱真实开箱解锁、互斥群系单选与伪造输入拒收、跨维度硬约束置灰禁用、关闭模组与取消玩家触发退场，以及非常规群系 `/fillbiome` 同步回退。

## 性能

额外指定 `--mod $sparkJar --spark-seconds 35`。探针在受控实体开始推进后发起目录重建，等待代次更新和工作队列收敛，保存 TPS、MSPT、实体与服务器 tick 和 spark 文件。spark 配置已启用后台启动采样时，`--spark-cold` 会在初始队列收敛后另存启动采样。用相同的安装、模组、世界、配置和采样时长做产物前后对照。使用本地 spark 产物解析调用栈和采样窗口。

```powershell
java -cp $sparkJar tools/probes/loot_injection/SparkProfileSummary.java $profile 'Server thread' LootProbabilitySimulation ArchaeologyJournalServerCatalog
```

原始观察保存在 `result.json`、`server-process-*.log` 和当次会话的 spark 目录。客户端探针的截图路径记录在 `result.json`。
