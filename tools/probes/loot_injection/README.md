# 战利品注入探针

用发布 JAR 在独立 NeoForge 世界核对生效规则、抽取结果、概率和配置变动。需要客户端观察时，用现有探针运行器打开考古笔记并采集截图。需要性能对照时，用相同的命令和输入分别运行两份产物。

Python runner 负责准备隔离实例、按场景顺序调用服务器和校验 JSON。`observe.js` 从运行实例读取有效表、按序 GLM 路径、调用位点及概率。夹具 JAR 的 `loot_injection` 函数执行实际 `/loot` 抽取。`worldDraws` 将实体掉落与概率证据并列核对。

## 启动

准备 `build/probes/artifact.json` 和[本地探针配置](../../../docs/guides/probes.md#2-环境准备与快速校验)。普通 NeoForge 服务端方式另需用官方安装器准备 `--installed-server` 指定的目录。探针将该安装的 `libraries` 路径写入会话启动参数，世界和配置由当次运行目录持有。

```powershell
.\gradlew.bat -p tools/probes/loot_injection/fixture jar
python tools/probes/loot_injection/run.py --artifact $artifact --config $config --output $output `
  --installed-server $installedNeoForge --neoforge 21.1.268 `
  --expect tools/probes/loot_injection/fixture.json `
  --mod tools/probes/loot_injection/fixture/build/libs/loot-injection-fixture.jar
```

`--output` 指向新目录。用多个 `--mod` 或 `--mods-dir` 装载同一组附加模组。使用 `--world` 与 `--server-config` 显式指定复制源。`manifest.json` 记录输入路径、NeoForge 启动参数和模组摘要。`--offline` 将开发运行器的 Gradle 解析切换到已有缓存。`--language zh_cn` 指定客户端语言。大型整合包可用 `--heap-gib` 固定配对试验的 JVM 最大堆。

| 断言文件 | 附加输入 | 观察 |
| --- | --- | --- |
| `fixture.json` | 本目录的 GLM 夹具 JAR | 加载期追加与替换、改名 GLM、同类实例参数、直接实现、条件禁用、Mixin 转换、真实抽取 |
| `joint-input.json` | 本目录的 GLM 夹具 JAR | 同边际不同联合分布、前序列表与上下文参数条件、子表非空替换、调用位点、真实 `/loot` 抽取及考古笔记显示 |
| `archaion.json` | Archaion 及 AAA Particles | 真实第三方 GLM 的有效定义、raw 子表和地图区间 |
| `artifacts.json` | Artifacts、Curios、`--datapack tools/probes/loot_injection/ordered-probability` | 非空替换、追加、循环引用、关闭饰品掉落后的概率 |
| `artifacts-ui.json` | Artifacts、Curios、`--language zh_cn` | 真实客户端同步、概率卡片文案和截图 |
| `direct-items.json` | Nautec、GeckoLib、Curios、Flame Chase Artifacts、`--datapack tools/probes/loot_injection/independent-drops` | 二次条件判定、容器组件、同签名逐件抽签 |
| `pack-check.json` | 同口径整包模组、配置和世界副本 | 队列收敛，以及远古城、冷水废墟和沙漠水井各自的规则与概率 |

断言 JSON 用 `tables` 声明待观察的表及预期字段。每个表会校验调用位点身份唯一且带有位置。`audit` 声明规则 ID 和实现类型供探针定位。`draws` 通过 loot API 按指定种子获取返回列表，`worldDraws` 则经 mcfunction 执行服务端 `/loot` 并读取真实掉落实体。`configuration` 是隔离配置文本的替换及下一资源代次的预期结果。带 `client` 的场景通过开发运行器启动双端，`search` 用于定位截图页面。

Archaion 用例可加 `--native-map tools/probes/loot_injection/archaion-map.json`。此用例使用全新普通世界，保存概率重建后的地图文件列表，再用固定种子的真实箱子确认探索地图可以生成并入档。

`hosts.py --artifact $artifact --config $config --output $output --lootr $lootrJar` 启动双端，在同一个世界核对钓鱼场景回包、真正抽取和 Lootr 开箱记账。

## 性能

额外指定 `--mod $sparkJar --spark-seconds 35`。探针在受控实体开始推进后发起目录重建，等待代次更新和工作队列收敛，保存 TPS、MSPT、实体与服务器 tick 和 spark 文件。spark 配置已启用后台启动采样时，`--spark-cold` 会在初始队列收敛后另存启动采样。用相同的安装、模组、世界、配置和采样时长做产物前后对照。使用本地 spark 产物解析调用栈和采样窗口。

```powershell
java -cp $sparkJar tools/probes/loot_injection/SparkProfileSummary.java $profile 'Server thread' LootProbabilitySimulation ArchaeologyJournalServerCatalog
```

原始观察保存在 `result.json`、`server-process-*.log` 和当次会话的 spark 目录。客户端探针的截图路径记录在 `result.json`。
