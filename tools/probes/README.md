# NeoForge 探针

探针使用独立 NeoForge 启动工程和指定构建 JAR，采集真实游戏内的命令返回、服务端状态、客户端镜像和 PNG。用例按需使用控制台日志或 AutoJS。界面外观和操作手感由用户复核。

实装 GLM、加载期注入和整包概率回归使用[战利品注入探针](loot_injection/README.md)。

新增或修改探针见[探针编写指南](../../docs/guides/probe-authoring.md)。

## 本地运行

Agent 调用前先按根目录 `AGENTS.md` 的「探针调用授权」核对授权范围。

`tools/probes/run.py` 提供 `env` 环境管理、回归与素材用例选择，以及 `loot-injection`、`inspect-tooltips` 和 `benchmark` 专项命令。

按[环境准备](../../docs/guides/probes.md#2-环境准备与快速校验)设置本地配置和依赖。可用 `python tools/probes/run.py env --init` 生成配置并用 `--show` 核对最终生效值与来源。命令日志用例只需要 `acceptEula`。可通过 `java` 与 `heapGib` 指定 JVM 路径与最大堆，默认使用独立运行工程的 Java 21 Toolchain 与 `2 GiB` 堆内存。 [Minecraft EULA](https://aka.ms/MinecraftEULA)

配置 `sparkJar` 后，独立会话会在各启动端装入 Spark。专项若显式传入 Spark JAR，运行器优先选用该文件，并将实际来源与 SHA-256 写入 `profilingDependencies`。Spark 辅助函数从服务端控制台采集 TPS 和剖析文件，并使用 `SparkProfileSummary.java` 读取服务端线程热点。

启用 `-Dusb.loot.profile=true` 的客户端桥接会在 `[usb-journal-wire]` 日志记录索引、详情和调用说明的请求与分片，以及撤销、场景请求和测量回包。按连接、流和票据可核对分片偏移、压缩编码及正文大小。

AutoJS 使用 `/mcp` 的 `initialize → tools/list → status → eval_js`；每端独立进程、端口和 JS 作用域。脚本使用 `Java.loadClass`，仅依赖 Rhino，无需安装 KubeJS。客户端需要可用的桌面与 OpenGL 环境。Windows 使用 `--background` 或本地配置 `background: true` 在独立 desktop 启动客户端；启动器保留原生进程所有权，不切换用户输入 desktop。服务端与 Gradle 隐藏控制台运行。游戏与 MCP 仅监听 loopback，端口须互异且空闲。

```powershell
python tools/probes/run.py --list
python tools/probes/run.py --validate --only runtime-artifact
python tools/probes/run.py --only runtime-artifact
python tools/probes/run.py --background --only scan-take-journal --only journal-viewport
python tools/probes/run.py --background --artifact build/probes/artifact.json --suite journal-catalog
python tools/probes/run.py --background --artifact build/probes/artifact.json --suite core
python tools/probes/run.py --background --artifact build/probes/artifact.json --suite all
python tools/probes/run.py --background --artifact build/probes/artifact.json --only ui-member-tree --only ui-form-bodies
python tools/probes/run.py --background --artifact build/probes/artifact.json --only recipe-card-export
python tools/probes/run.py --background --artifact build/probes/artifact.json --suite assets --recipe-card-sealing-previews
python tools/probes/run.py --artifact build/probes/artifact.json --only cat-bond-command
python tools/probes/run.py --background --artifact build/probes/artifact.json --only wiki-reader-screenshot --language zh_cn
python tools/probes/run.py loot-injection --plan --scenario joint-input
python tools/probes/run.py loot-injection --background --scenario joint-input
python tools/probes/run.py inspect-tooltips --background --artifact build/probes/artifact.json --lang both --shift both
```

宿主构建和各会话串行执行。已有本次构建时，可传 `--artifact build/probes/artifact.json` 使用 Gradle `writeProbeArtifact` 生成的发布物清单。控制台输出本轮证据目录。运行目录和临时脚本遵循[运行目录与证据](../../docs/guides/probes.md#运行目录与证据)。

运行前用 `--list` 查看用例、套件、启动端、AutoJS 需求和夹具。通过 `--only` 精确选例，重复时保留首次出现的位置。`--suite core` 运行日常回归，`--suite journal-catalog` 与 `--suite journal-ui` 运行专项，`--suite all` 运行全部非资产、非手动的自动功能用例；配方卡片等发布素材由 `--suite assets` 或 `--only recipe-card-export` 单独运行。`--validate` 输出会话计划。

已授权的 AutoJS 探针在准备隔离会话前运行[静态门禁](../checks/check-probes.py)（该门禁同时已并入 `tools/checks/check-all.py`）。门禁核对 Python 语法、Java `@java` 契约、环境配置键、孤儿场景 JSON、未挂接 GLM、`selection.py` 必验 `Check` 闭环、自证汇总反模式以及桥接层反射白名单。发现漂移时中止启动并报告行号。

## 战利品数据流

`run.py loot-injection` 运行战利品数据流模块，按场景核对加载的战利品表和修改器、真实抽取、服务端概率及客户端笔记显示。模块与回归用例共用 NeoForge 会话运行器。整包、原生宿主和 Spark 采样由该模块按需启动，场景与参数见[战利品数据流探针](loot_injection/README.md)。

## 命令日志与素材

- `cat-bond-command` 启动隔离服务端。看到提示后，用已安装相同宿主 Mod 的 Minecraft 1.21.1 NeoForge 客户端连接显示的地址。实际玩家进服后，运行器经 stdin 触发数据包函数并核对羁绊返回值。`commandLog` 保存本轮日志及字节位置。
- `--suite assets` 为 `en_us`、`zh_cn` 分别生成 JEI 配方卡片、猫之瞳工作台截图、可疑解析仪范围扫描 HUD 截图和考古笔记截图。每个素材用例使用独立会话。可重复指定 `--language` 选择语言和顺序。单个素材用例默认 `en_us`。[JEI 配方卡片](#jei-配方卡片)
- 范围扫描用例在 HUD 聚焦后自动触发原版 F2，可与其余素材一起在 Windows 后台采集。考古笔记用例通过实际扫描和取物生成发掘记录，然后依次采集首页、已解锁及未解锁表、日志详情、场景、模拟装备、宽屏工作台及物品获取详情。
- 在控制台给出的运行目录打开 `index.html`，按用例和语言打开相应 PNG 或配方清单。截图保存在编号会话目录，JEI 卡片和清单保存在对应会话的 `recipe-cards/`。选定发布素材后复制到文档图片目录。

> `run.py inspect-tooltips` 在单次双端会话内通过热切语言、服务端真实猫族同步与容器槽位真实悬停检查物品 Tooltip 的双语文案、配色与行宽，经 `ExecutionResult` 落盘 `tooltip-report.json`、`tooltip-report.md`、悬停 PNG 与四块式报告。可用 `--lang`、`--shift` 和 `--items` 选择样本，或传 `--no-screenshots` 只采集结构化信息。[Tooltip 脚本](scripts/tooltip_inspect.js)

运行器先请求游戏正常退出，以保留存档。Windows 上 Gradle 和每个游戏进程在执行前加入本次启动的 Job Object。回收时等待仍存活的子进程退出，运行器异常退出时由系统终止 Job 中的进程。游戏进程的回收结果记入会话清单。超时后的 AutoJS 动作先查询结果，状态不明时结束实例。退出码 `0` 为选定集合通过，`1` 为业务断言失败，`2` 为配置、协议、采集或环境错误。

### JEI 配方卡片

`--only recipe-card-export` 由桥接中的 JEI 插件在帧末绘制实际 JEI 布局，Python 串行导出 PNG。可重复传入 `--language en_us --language zh_cn` 分别导出两种语言。

- `--recipe-card-namespace` 默认 `unsuspiciousblock`，传 `"*"` 查询全部。用 `--recipe-card-category` 和 `--recipe-card` 指定 JEI 分类 ID 和配方 ID。同一维度的重复参数取并集，跨维度取交集，匿名配方按分类命名空间匹配。
- `--recipe-card-scale` 使用整数倍率，默认 `3`。`--recipe-card-variant` 默认选择第一个候选，每个槽位按原候选顺序取模，动态产物随展示输入更新。
- `--recipe-card-sealing-previews` 补齐符合筛选条件的沙子和沙砾封装示例。工具用实际配方试合成钻石并核对容器内容。
- `--recipe-card-mekanism <jar>` 将指定的 Mekanism NeoForge JAR 装入导出会话的两端。

导出会话只在客户端装入 JEI 和配方卡脚本，`manifest.json` 的 `probeBridge` 和 `clientDependencies` 记录桥接与 JEI 产物。脚本通过 `Probe.*` 推进和分页读取清单，按原请求 ID 查询导出状态。JEI runtime 重载会使旧清单和待绘制请求失效，已进入写盘阶段的请求继续发布终态。[配方卡脚本](scripts/recipe_cards.js) · [导出用例](probelib/recipe_cards.py)

`probe-run.json` 通过 `recipeCardManifest` 关联 `recipe-cards.json`。清单保存配方身份、请求 ID、状态、语言、像素尺寸、实际展示槽位与 PNG 摘要。匿名配方位置在当前 JEI 清单内有效。导出中断时可以从清单查看已完成的图片和最后一次记录的请求状态。导出错误日志带 `[usb_probe_bridge]` 标记。

## 运行拓扑与证据

```mermaid
flowchart TD
    Gate["专项选择与隔离会话规划"] --> Artifact["校验环境并确定发布 JAR"]
    Artifact --> Stage["独立 NeoForge 启动材料与隔离 mods"]
    Stage --> Server["专用服务器：独立存档和测试数据包"]
    Server --> Logs["mcfunction、stdin 与服务端日志"]
    Server --> Control["AutoJS 短调用与动作结果登记"]
    Control --> Assert["核心逻辑、真实 tick 与服务器断言"]
    Control --> Client["真实客户端进入世界与正常输入"]
    Client --> PNG["UI Kit 帧末 PNG 或原版 F2"]
    Client -. "可选 recipe-card-export" .-> Cards["探针桥接接入 JEI，帧末导出 PNG"]
    Assert --> Record["probe-run.json 与 manifest.json"]
    Logs --> Record
    PNG --> Record
    Cards --> Record
    Record --> Report["JUnit XML、HTML 与日志链接"]
```

`probelib/selection.py` 登记用例及启动需求，并按 `session_key` 聚合非 `own_world` 用例以共享会话（减少非相邻用例导致的重复 JVM 启动），改写世界的用例保持独立会话。核心回归的多会话批次按输入指纹复用启动材料及桥接、夹具 JAR。各会话独立保存模组副本、配置、世界、缓存和日志。隔离环境默认关闭 AutoJS `logEval` 整段脚本回显，改在 `{side}-rpc-{pid}.jsonl` 记录精简请求摘要与 `actionId`。会话的 `manifest.json` 记录产物、夹具摘要、进程与图形环境。

会话结束后，`metrics` 记录阶段耗时、Gradle 调用、游戏 JVM 启动、重载命令和分端 RPC 请求及响应字节。`preparations` 标记独立准备、首次构建、复用或失效。核心入口的 `probe-run.json` 汇总整批数据。阶段耗时存在嵌套，比较总耗时使用最外层 `elapsedMs`。

`datapack/` 保存世界搭建函数和固定夹具，控制台或 JS 可调用同一函数。`scripts/` 负责读取游戏状态、操作真实客户端和检查双端同步。Python 场景复用 Case 编排动作和等待，`probelib/screenshots.py` 统一采集和校验 PNG。UI 从活动布局按业务 key 或语义选择器解析命中，经 Screen 和 NeoForge Hook 派发。

`scripts/shared.js` 统一双端的物品签名和日志条目表示。服务端保存完整历史、终身累计与来源统计。客户端从 `JournalMirror` 读取日志摘要，并在实际日志页打开后核对已同步的条目。Java long 经十进制字符串传递，Python 计算时转 int。扫描和淘洗的实物数量预期来自固定场景，日志身份差集与终身累计增量用于识别新结算。

场景模块负责区块加载、布景回执和玩家落点同步。Case 按用例登记资源，在清理时恢复窗口、GUI scale、已登记的玩家状态和 op 权限。领域脚本清理各自创建的实体与材料。重启保留本次会话的存档，清理通过 Runtime 当前连接执行。业务等待超时记为 fail。启动、场景、布局和采集前置失败记为 error。[探针编写指南](../../docs/guides/probe-authoring.md)

UI 场景通过 Case 执行动作、等待活动布局并采集完成帧。`scripts/ui_scenarios.js` 装配注册配置对应的真实 Screen。`probelib/desktop.py` 管理独立 desktop，`probelib/windows_process.py` 持有 Windows 进程树。Runtime 关闭客户端后释放 desktop。`manifest.json` 保存运行进程、退出码和 desktop 状态。

`probe-run.json` 等主记录是唯一判定源，固定四块式 `index.html`（改动结果、日志异常、玩家界面、缺口）与规范 `junit.xml`（含 `<skipped>`）从已持久化状态派生，并由 `probelib/log_scanner.py` 统一扫描分端日志、stderr、崩溃报告与 RPC 轨迹。全部探针运行入口（含 `loot-injection`、`benchmark` 与 `inspect-tooltips`）均经 `probelib/workspace.py` 落盘至 `.local/probes/runs/<run_name>/`，由 `probelib/execution.py`（`ExecutionResult`）原子替换发布终态。状态分为 `pass`、`fail`、`error`、`skipped`、`not_covered`：任一项 `error` 或清理失败返回 `2`（同时保留 `primaryStatus`/`primaryFailure`），否则任一项 `fail` 返回 `1`，其余返回 `0`；存在必验覆盖缺口时标记 `acceptable: false`，不可仅凭退出码 `0` 结案。Agent 统一通过 [`tools/diagnostics/probe_digest.py`](../diagnostics/probe_digest.py) 读取紧凑摘要与按字节偏移切片。

## 核心用例与选择

用例纳入条件：属于核心玩法、有确定输入和独立预期、需要重复执行，并且容易跨层回归或难以逐次人工核对。优先覆盖记账、结算、同步、持久化和输入坐标的交汇处。

| 用例 | 集合 / 证据 | 关注点 |
|---|---|---|
| `runtime-artifact` | core / server | 指定发布 JAR 来源与摘要、专用服务器加载 |
| `scan-take-journal` | core / gui | 扫描发现与实物交付分开、主副手让位、pending、去重、双端日志；详情/奇数窗口命中与搜索保持、取消清空、代表 PNG |
| `journal-restart` | core / gui | 正常停服与空缓存同步恢复进度、上下文、时间、备注及历史，重复登录奖励去重和详情 PNG |
| `panning-settlement` | core / server | 正常客户端长按、会话时钟、切换目标、短按释放、移开视线中断与不支持变体拒绝 |
| `panning-generation` | 专项 / server | 区块接缝中性采样、特殊再生的锚点、来源和账本到期 |
| `cat-player-journey` | core / server | 真实携带绑定、主人喂食受伤猫、食物/治疗/羁绊/镜像与冷却 |
| `journal-viewport` | 专项 / gui | 窗口/GUI scale 矩阵、窄/奇数窗输入命中、阅读状态、模态 resize 和 Tooltip PNG |
| `ui-member-tree` | 专项 / gui | 双向 Tab、离焦字符、resize 旧释放、模态遮挡与唯一业务 key |
| `ui-form-bodies` | 专项 / gui | 正文输入、数字过滤、Tab reveal、管理语言草稿、经 `IConfigScreenFactory` 的配置失败/重置/取消及窄窗 PNG |
| `cat-carried-binding` | 专项 / server | 第一层标本箱绑定写回、他人身份、额外空白信物规则 |
| `simulation-reload` | 专项 / gui | 实际场景页提交、重载后新代次场景结果 |
| `creative-tab` | 专项 / gui | 创造模式界面实际翻页可见本模组标签、名称、图标、非空物品与当前页截图 |
| `journal-catalog-loading` | 专项 / gui | 冷缓存完整目录、未解锁子表的静态候选、基准回填与阅读位置 |
| `journal-wire-cache` | 专项 / gui | 目录与压力表网络分片完整性、压缩编码及客户端磁盘缓存坏块重传恢复 |
| `core-architecture-inventory` | 专项 / server | 标本箱主副手交付、失落书页锻造、自然骨块、陶轮及商猫卸载到期 |
| `core-architecture-catalog` | 专项 / server | 纯服务端组合条目、内联引用、目录重建、坏分类回滚与投影结果 |
| `merchant-trade-pool` | 专项 / server | 高权重报价与无效条目过滤 |
| `core-architecture-storage` | 专项 / server | 商人与淘洗点旧 NBT 的一次迁移、正常停服与重启读取 |
| `loot-parsing-ui` | 专项 / gui | 正交复合 Debug 表真实开箱/刷扫、单页批量文本/布局硬断言、GLM 计入/排除/恢复契约与自然预设覆盖 |
| `cat-bond-command` | 手动 / server | 真实玩家进入后，经储存读回固定命令的羁绊值 |
| `wiki-workshop-screenshot` | assets / gui | 中英工作台、Tooltip 或附魔候选、UI Kit 帧末 PNG |
| `wiki-reader-screenshot` | assets / gui | 沙地范围扫描、埋藏物实测与自动 F2 截图 |
| `wiki-journal-screenshot` | assets / gui | 首页、战利品表、发掘日志、场景与浮层 PNG |
| `recipe-card-export` | assets / gui | JEI 布局、筛选清单、串行 PNG、请求状态与来源清单 |

模拟拒绝例用未签发工具触发真实网络回执。重载后的接收检查分别投递旧代和同代的对照负载，除代次外，两份负载的表、哈希、输入键与样本标记相同。两次分别读取客户端缓存，以验证接收或丢弃。

| 改动落点 | 定向集合 |
|---|---|
| 依赖、打包、平台启动 | `runtime-artifact` |
| 扫描、挖取、日志结算 | `scan-take-journal`、`journal-restart` |
| kit 视口、输入树、笔记布局 | `scan-take-journal`、`journal-viewport`、`ui-member-tree` |
| 配置、表单正文、管理详情 | `ui-form-bodies` |
| 猫族关系、喂食或携带扫描 | `cat-player-journey`、`cat-carried-binding` |
| 淘盘与淘洗点 | `panning-settlement`、`panning-generation` |
| 模拟、目录重载、传输与磁盘缓存 | `journal-catalog-loading`、`journal-wire-cache`、`simulation-reload` |
| wiki 配方卡片导出 | `recipe-card-export` |
| 公共网络或玩家生命周期 | 全部受影响的同步/恢复用例 |

## 性能基准

`run.py benchmark` 复用 NeoForge 隔离运行器和发布物清单。`list` 枚举负载，`run --only <id>` 采样，`compare` 离线读取两份原始 JSON。功能用例的通过条件由业务断言决定，性能结果有自己的记录与退出码。

```powershell
python tools/probes/run.py benchmark list
python tools/probes/run.py benchmark run --only loot-projection --artifact build/probes/artifact.json --run-dir .local/probes/runs/candidate
$baseline = '.local/probes/runs/baseline/benchmark.json'
$candidate = '.local/probes/runs/candidate/benchmark.json'
python tools/probes/run.py benchmark compare $baseline $candidate --report .local/probes/runs/candidate/perf.md --csv .local/probes/runs/candidate/perf.csv
```

| 负载 | 计量边界 |
| --- | --- |
| `loot-projection` | 已编译引用图上的根表投影，包含新投影器初始化。 |
| `catalog-codec` | 已稳定目录的实际 Codec 编码。另报编码字节数。 |
| `shimmer-ledger` | 固定自然条目、新 tick、无到期时的账本维护。 |
| `journal-simulation` | 正式重建命令到观测到队列排空，附逐表的服务端线程计时、任务历时、捕获与发布用时。 |
| `journal-visible` | 目录同步可见、选表后的概率可见及共享回填。输出 Python 轮询观测区间，并记录点击前已有概率的轮次。 |

扩展负载时在 [基准注册](probelib/benchmarks.py) 声明所需端、夹具、主指标、缓存口径和固定输入。采样函数返回原始指标与负载身份，另核对正确的业务产物。同步 Java 计时使用线程内单调时钟，跨 tick 计时由 Python 发起和观察。各轮在正常 tick rate 下串行采集。冷缓存目录负载在预热后的同一 JVM 内按轮重建。

比较要求负载、环境、缓存、profile 模式、采样配置和单位一致。先同机运行同产物确认波动，再交替采样基线与候选。原始文件保留各轮样本；输出包括中位数和离散程度，样本充足时附 p95。指定 `--absolute`、`--percent` 与 `--min-samples` 后，主指标同时超过两种阈值时返回 `1`。采样及兼容比较返回 `0`，不可比较或采集错误返回 `2`。

依赖与验证入口见[仓库工具](../README.md)。授权与运行命令见[探针使用指南](../../docs/guides/probes.md)。
