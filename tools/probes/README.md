# NeoForge 探针

探针用指定构建实机采集玩家输入、命令回执、服务端状态、客户端镜像和原图。脚本可解析日志；多模态 Agent 逐张打开原图，将实际输入输出与独立业务预期对照。执行与归因见[探针使用指南](../../docs/guides/probes.md)，新增场景见[编写指南](../../docs/guides/probe-authoring.md)。

## 本地运行

下列入口包括预检和采样均需用户当轮明确授权。命令是独立示例，只执行获准的范围。

`tools/probes/run.py` 提供 `env` 环境管理、回归与素材用例选择，以及 `loot-injection`、`inspect-tooltips` 和 `benchmark` 专项命令。

按[环境准备](../../docs/guides/probes.md#2-环境准备与快速校验)设置本地配置和依赖。可用 `python tools/probes/run.py env --init` 生成配置并用 `--show` 核对最终生效值与来源。可通过 `java` 与 `heapGib` 指定 JVM 路径与最大堆，默认使用独立运行工程的 Java 21 Toolchain 与 `2 GiB` 堆内存。 [Minecraft EULA](https://aka.ms/MinecraftEULA)

配置 `sparkJar` 后，独立会话会在各启动端装入 Spark。专项若显式传入 Spark JAR，运行器优先选用该文件，并将实际来源与 SHA-256 写入 `profilingDependencies`。Spark 辅助函数从服务端控制台采集 TPS 和剖析文件，并使用 `SparkProfileSummary.java` 读取服务端线程热点。

启用 `-Dusb.loot.profile=true` 的客户端桥接会在 `[usb-journal-wire]` 日志记录索引、详情和调用说明的请求与分片，以及撤销、场景请求和测量回包。按连接、流和票据可核对分片偏移、压缩编码及正文大小。

AutoJS 使用 `/mcp` 的 `initialize → tools/list → status → eval_js`；每端独立进程、端口和 JS 作用域。脚本经 `Probe.type` 封装调用 `Java.loadClass`，仅依赖 Rhino，无需安装 KubeJS。客户端需要可用的桌面与 OpenGL 环境。Windows 使用 `--background` 或本地配置 `background: true` 在独立 desktop 启动客户端；启动器保留原生进程所有权，不切换用户输入 desktop。服务端与 Gradle 隐藏控制台运行。游戏与 MCP 仅监听 loopback，端口须互异且空闲。

宿主构建和各会话串行执行。已有指定构建时，可传 `--artifact build/probes/artifact.json` 使用 Gradle `writeProbeArtifact` 生成的发布物清单。控制台输出本轮证据目录，目录与文件约定见[运行目录与机器结果](../../docs/guides/probes.md#3-运行目录与机器结果)。

```powershell
python tools/probes/run.py --background --artifact build/probes/artifact.json --only scan-take-journal --only journal-restart
python tools/probes/run.py --background --artifact build/probes/artifact.json --suite journal-catalog
python tools/probes/run.py --background --artifact build/probes/artifact.json --suite assets --recipe-card-sealing-previews
python tools/probes/run.py --background --artifact build/probes/artifact.json --only wiki-reader-screenshot --language zh_cn
```

已授权的 AutoJS 探针在准备隔离会话前运行[静态门禁](../checks/check-probes.py)（该门禁同时已并入 `tools/checks/check-all.py`）。门禁核对 Python 语法、探针目录与夹具组、`Check` 声明完整性、脚本模块存在性、按实际会话端集合检查重复导出与 `Probe` 引用、桥接公开操作清单及参数数量、宿主类型隔离、环境配置键、战利品场景结构与装配、未挂接 GLM 与自证汇总反模式。发现漂移时中止启动并报告位置。

## 战利品数据流

`run.py loot-injection` 运行战利品数据流模块，按场景核对加载的战利品表和修改器、真实抽取、服务端概率及客户端笔记显示。模块与回归用例共用 NeoForge 会话运行器。整包、原生宿主和 Spark 采样由该模块按需启动，场景与参数见[战利品数据流探针](loot_injection/README.md)。

## 素材与物品提示

- `--suite assets` 为 `en_us`、`zh_cn` 分别生成 JEI 配方卡片、猫之瞳工作台截图、可疑解析仪范围扫描 HUD 截图和考古笔记截图。每个素材用例使用独立会话。可重复指定 `--language` 选择语言和顺序。单个素材用例默认 `en_us`。[JEI 配方卡片](#jei-配方卡片)
- 范围扫描用例在 HUD 聚焦后自动触发原版 F2，可与其余素材一起在 Windows 后台采集。考古笔记用例通过实际扫描和取物生成发掘记录，然后依次采集首页、已解锁及未解锁表、日志详情、场景、模拟装备、宽屏工作台及物品获取详情。
- 在控制台给出的运行目录打开 `index.html`，按用例和语言打开相应 PNG 或配方清单。截图保存在编号会话目录，JEI 卡片和清单保存在对应会话的 `recipe-cards/`。选定发布素材后复制到文档图片目录。

`run.py inspect-tooltips` 在同一双端会话切换语言，保存 `tooltip-report.json`、`tooltip-report.md` 和悬停 PNG。用 `--items` 指定逗号分隔的精确样本 ID，如 `--items specimen_box_filled --lang zh_cn --shift down`。核对[同次悬停读回](scripts/tooltip_inspect.js)的语种、物品、槽位与键态，输入不符登记缺口。`--no-screenshots` 只检查文本、色值和行宽，不覆盖可见布局。

### JEI 配方卡片

`--only recipe-card-export` 由桥接中的 JEI 插件在帧末绘制实际 JEI 布局，Python 串行导出 PNG。可重复传入 `--language en_us --language zh_cn` 分别导出两种语言。

- `--recipe-card-namespace` 默认 `unsuspiciousblock`，传 `"*"` 查询全部。用 `--recipe-card-category` 和 `--recipe-card` 指定 JEI 分类 ID 和配方 ID。同一维度的重复参数取并集，跨维度取交集，匿名配方按分类命名空间匹配。
- `--recipe-card-scale` 使用整数倍率，默认 `3`。`--recipe-card-variant` 默认选择第一个候选，每个槽位按原候选顺序取模，动态产物随展示输入更新。
- `--recipe-card-sealing-previews` 补齐符合筛选条件的沙子和沙砾封装示例。工具用实际配方试合成钻石并核对容器内容。
- `--recipe-card-mekanism <jar>` 将指定的 Mekanism NeoForge JAR 装入导出会话的两端。

导出会话只在客户端装入 JEI 和配方卡脚本，`manifest.json` 的 `probeBridge` 和 `clientDependencies` 记录桥接与 JEI 产物。脚本通过 `Probe.*` 推进和分页读取清单，按原请求 ID 查询导出状态。JEI runtime 重载会使旧清单和待绘制请求失效，已进入写盘阶段的请求继续发布终态。[配方卡脚本](scripts/recipe_cards.js) · [导出用例](probelib/recipe_card_cases.py)

`probe-run.json` 通过 `artifacts` 中的 `recipe-card-manifest` 产物关联 `recipe-cards/recipe-cards.json`。清单保存配方身份、请求 ID、状态、语言、像素尺寸、实际展示槽位与 PNG 摘要。匿名配方位置在当前 JEI 清单内有效。导出中断时可以从清单查看已完成的图片和最后一次记录的请求状态。导出错误日志带 `[usb_probe_bridge]` 标记。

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
    Assert --> Record["用例、会话清单与原件"]
    Logs --> Record
    PNG --> Record
    Cards --> Record
    Record --> Publish["进程收尾后扫描日志并发布机器结果"]
    Publish --> Primary["probe-run.json 与日志索引"]
    Publish --> JUnit["JUnit XML"]
    Primary --> Review["校验原件与分项复核"]
    Review --> Report["HTML 与离线摘要"]
    Review -->|提交判断| Primary
```

[`selection.py`](probelib/selection.py) 先发现并校验全部 `*_cases.py` 声明，`--only` 只筛选执行项。重复 ID 按首次出现去重，按启动键首次出现的顺序逐组串行，组内保留输入顺序并合并脚本。同档场景逐项复位；独立世界、手动用例和素材分别隔离，素材按语言展开。

例如依次选择 `scan-take-journal`、`journal-restart`、`journal-viewport` 时，扫描取物与视口先共用一档，重启恢复另起一组。补验只列未通过 ID；布景缺少日志时仅生成必要的真实记录。

[`LaunchNeeds.scripts`](probelib/definition.py) 按启用 AutoJS 的端展开基础脚本及用例声明。静态门禁、计划预览和 `Runtime` 使用同一清单。启动、重启和资源重载均按清单顺序安装脚本。

核心回归与战利品批次按输入指纹复用准备材料及桥接、夹具 JAR。各会话独立保存模组副本、配置、世界、缓存和日志。`manifest.json` 记录产物、夹具摘要、脚本模块、进程与图形环境。

- [RPC 轨迹](probelib/autojs.py)：每端进程独占 `{side}-rpc-{pid}.jsonl`，保留请求参数、响应 `body` 和耗时，脚本安装记录代次和长度。步骤内调用带 `stepId`，关联动作时带 `actionId`。连接阶段代次为 0，首次安装为 1，重装递增。
- [通知](bridge/src/main/java/com/meteorite/tools/probe/client/NotificationProbe.java)：客户端保留最近 64 条聊天、系统消息、覆盖提示与 Toast，按序号增量读回。步骤保存通知文本、时点、隐藏标记及来源 RPC；跨步骤或重装时归属不明的事件写入会话清单的 `sessionNotifications`，漏序登记为证据缺口。
- [进程日志](probelib/runtime.py)：步骤按端、PID 和 stdout / stderr 记录文件及字节区间。重启步骤跨新旧进程，后续步骤只跟踪在用进程。核心会话另在 `tailLogs` 保留关闭期间的日志区间。

会话结束后，`metrics` 记录阶段耗时、Gradle 调用、游戏 JVM 启动、重载命令和分端 RPC 请求及响应字节。`preparations` 标记独立准备、首次构建、复用或失效。核心入口的 `probe-run.json` 汇总整批数据。阶段耗时存在嵌套，比较总耗时使用最外层 `elapsedMs`。

`datapack/` 保存世界搭建函数和固定夹具。`scripts/` 读取游戏状态并操作真实客户端。UI 从活动布局按业务 key 或语义选择器解析命中，经 Screen 和 NeoForge Hook 派发。[截图模块](probelib/screenshots.py)负责采集和 PNG 文件完整性检查。

`scripts/shared.js` 统一双端的物品签名和日志条目表示。服务端保存完整历史、终身累计与来源统计。客户端从 `JournalMirror` 读取日志摘要，并在实际日志页打开后核对已同步的条目。Java long 经十进制字符串传递，Python 计算时转 int。扫描和淘洗的实物数量预期来自固定场景，日志身份差集与终身累计增量用于识别新结算。

`Case` 恢复输入、窗口、玩家状态和权限。`Runtime` 负责关停客户端、服务端与隔离桌面，Windows 用 Job Object 持有进程树。按会话清单核对 PID、端口与回收结果，清理错误单列并阻止成功发布。JUnit 仅展示机器结果。

[证据模型](probelib/evidence.py)统一解析主记录、步骤、发现项和附件路径。[发布器](probelib/execution.py)通过[日志扫描器](probelib/log_scanner.py)建立分端日志、RPC 与崩溃报告索引。[复核判定](probelib/review.py)基于当前证据重算完整性和结论，供 [HTML](probelib/report.py) 和[离线摘要](../diagnostics/probe_digest.py)共用。

## 用例清单与选择

当轮获准后，`--list` 查 ID，`describe <id>` 查必验项与依赖，`plan --suite journal-ui` 查合并后的脚本和夹具。`--validate` 另查环境、端口与指定构建。

首轮按需选一个 `--suite`：`core` 为核心回归，`journal-catalog` 与 `journal-ui` 为专项，`all` 包含全部非素材、非手动功能用例，`assets` 采集 Wiki 与配方素材。不同套件可能包含相同用例。

定向补验使用一个或多个 `--only`，例如 `--only smithing-swap`、`--only ui-management-draft` 或 `--only loot-ui-glm`。不要用整套命令重跑已通过的模块。

## 性能基准

基准和对照采样须事先明确授权构建、负载与轮次。`run.py benchmark` 复用 NeoForge 隔离运行器，`list` 枚举负载，`run --only <id>` 采样，`compare` 离线对照两份原始 JSON。预先约定的对照采样与失败后的定向补验分开执行。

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

比较要求负载、环境、缓存、profile 模式、采样配置和单位一致。仅在授权方案内做同机波动测量和基线、候选交替采样。保留各轮原始样本；输出中位数和离散程度，样本充足时附 p95。指定 `--absolute`、`--percent` 与 `--min-samples` 后，主指标同时超过两种阈值时返回 `1`。采样及兼容比较返回 `0`，不可比较或采集错误返回 `2`。

依赖与验证入口见[仓库工具](../README.md)。授权与运行命令见[探针使用指南](../../docs/guides/probes.md)。
