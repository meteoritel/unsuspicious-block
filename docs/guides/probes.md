# 探针使用与诊断指南

本指南说明 NeoForge 探针的授权、运行与诊断。新增或修改探针见[探针编写指南](probe-authoring.md)。会话架构、素材入口和选跑矩阵见[探针工具](../../tools/probes/README.md)。

## 1. 授权与工具选择

Agent 调用任何探针前，须遵守仓库根目录 `AGENTS.md` 中的「探针调用授权」：

- 未获用户明确授权时，禁止主动执行探针脚本或启动带探针的游戏进程。
- 已获授权时，仅在用户允许范围内执行，并在完成后准确报告运行范围、截图路径与断言结果。
- 启动前按下列步骤设计和审查本次探针。

| 探针形态 | 存放位置 | 用途与生命周期 |
|---|---|---|
| **核心回归探针** | [`tools/probes/`](../../tools/probes/README.md) | 覆盖主链路记账、同步、持久化与关键视口；随代码长期演进并纳入 Git |
| **战利品数据流探针** | [`tools/probes/loot_injection/`](../../tools/probes/loot_injection/README.md) | 从主入口运行 GLM、真实抽取、宿主场景和考古笔记概率验证，按需采集 Spark |
| **命令日志 / Wiki 素材** | [`tools/probes/`](../../tools/probes/README.md#命令日志与素材) | 数据包函数与真实玩家验证、Wiki 界面截图、JEI 配方卡片 |
| **可复用专项巡检模板** | [`run.py inspect-tooltips`](../../tools/probes/README.md#命令日志与素材) | 纯检查全部物品 Tooltip 双语文案、色值、像素行宽与真实容器悬停 PNG |
| **性能基准** | [`run.py benchmark`](../../tools/probes/README.md#性能基准) | 单独采集真实负载并比较同口径原始记录 |
| **临时诊断 / 截图探针** | `.local/probes/scripts/` | 修改后定向验证 UI、切换语言截多图、排查崩溃 |

### 实机验收步骤

1. **真实链路。** 从玩家输入、真实宿主和数据包进入，观察实际开奖、领取、回包和界面变化。GUI 可使用 F2 保存游戏帧，同时配合双端日志或只读状态补足截图之外的信息。发现替换核心路径、直接写入被测结果、用实现回显自证的步骤时删除，并核对它的调用方。完成时，每个实际结果都能追溯到对应的外部动作。
2. **证据先于结论。** 保留原始返回值、耗时、进程输出（含 stderr）、HTTP 状态和响应头、错误内容、相关日志增量及前后状态。截图、日志与结构化结果使用同一运行目录。报告单列「非预期现象与副作用」，引用实际读数或帧。PASS／FAIL 仅用作索引。完成时，每项结论和异常都有可复核的证据链接。
3. **复合采集，串行收敛。** 同一构建、模组配置和世界尽量共用一次会话。一张复合表覆盖能共享准备步骤的路径，一次轻量查询采齐同一修订的关联状态。读完本轮证据后才启动下钻，只补缺失的观察。完成时，每个后续调用都对应已定位的证据缺口。

## 2. 环境准备与快速校验

首次在本机运行探针前完成以下步骤：

1. **构建宿主 JAR 与 Manifest**：从远程 Maven 解析固定的 UI Kit 版本，运行 `./gradlew.bat build writeProbeArtifact --no-daemon` 生成 `build/probes/artifact.json`。
2. **本地探针配置**。运行 `python tools/probes/run.py env --init` 生成 `.local/probes.json`（或复制 [`config.example.json`](../../tools/probes/config.example.json)），接受 Minecraft EULA 后设置 `"acceptEula": true`。配置契约见 `ProbeEnvironment`（含 `java`、`heapGib` 等键，未知键会在启动期拒绝）。所选用例需要 AutoJS 时，将 AutoJS 和 Rhino 的 NeoForge JAR 放入 `.local/probes/dependences/`，并在 `autojsJar` 与 `rhinoJar` 填入各自的绝对路径；需覆盖默认 JVM 或堆上限时设置 `java` 与 `heapGib`（或使用命令行 `--heap-gib`）。
3. **后台客户端**：Windows 在本地配置设置 `"background": true`，或命令行传入 `--background`。客户端在独立 desktop 内渲染，主桌面与系统鼠标保持原有归属；运行结果见 `manifest.json` 的 `desktop` 字段。
4. **检查端口与配置**。游戏服务端使用 `gamePort`，默认 25575。声明 AutoJS 的端独占对应 MCP 端口，服务端默认 25585，客户端默认 25586。选定端口须互异且空闲。可用 `python tools/probes/run.py env --show` 查看各键的最终生效值与来源。

需要 Spark 剖析时，在本地配置的 `sparkJar` 填入 NeoForge Spark JAR 的绝对路径。运行器校验模组 ID，将 Spark 装入会话声明的各端，并在 `manifest.json` 的 `profilingDependencies` 记录实际 JAR 和 SHA-256。空值适用于无需 Spark 的会话。

快速干跑验证配置与产物配对（不启动游戏进程）：

```powershell
python tools/probes/run.py env --show
python tools/probes/run.py --list
python tools/probes/run.py --validate --only runtime-artifact
```

### 运行目录与证据

核心回归、战利品专项、性能采样、Tooltip 巡检和临时诊断统一在 `.local/probes/runs/` 下创建新目录。每个会话持有自己的游戏配置、世界、模组副本、日志和截图。默认按时间命名。要给本轮指定名称，从仓库根目录传入 `--run-dir .local/probes/runs/<名称>`，选择尚不存在的子目录。相对路径以命令的工作目录为准。

临时脚本和夹具放在 `.local/probes/scripts/`。需要留存整轮证据时，保留运行目录并在任务归档中引用它。用于发布的截图从该目录挑选后再复制到对应素材目录。可在 IDEA 中把 `.local/probes/runs/` 标为 **Excluded**，避免项目分析索引运行文件。

## 3. 运行核心回归探针

`tools/probes/run.py` 串联「配置校验 → 运行目录准备 → 专用服务端 → 客户端 → `probe-run.json` 断言与 PNG 证据输出」。已有最新构建时传 `--artifact build/probes/artifact.json` 可跳过重复 Gradle 编译：

```powershell
# 运行指定核心用例
python tools/probes/run.py --background --artifact build/probes/artifact.json --only scan-take-journal --only journal-viewport
python tools/probes/run.py --background --artifact build/probes/artifact.json --only recipe-card-export

# 运行考古笔记目录专项或日常核心集合
python tools/probes/run.py --background --suite journal-catalog
python tools/probes/run.py --background --suite core

# 使用同一发布物运行全部非资产、非手动的自动功能回归
python tools/probes/run.py --background --artifact build/probes/artifact.json --suite all
```

判定与输出约定：

- 退出码：`0` 为选定用例全通过或仅有 skipped/not_covered，`1` 为业务断言失败，`2` 为配置、准备、MCP 协议、动作未完成、截图采集或清理错误；任一项 error 或清理失败优先于 fail。
- 判定源为 `probe-run.json`（专项命令分别为 `result.json`、`benchmark.json` 或 `tooltip-report.json`）。每个会话目录保存 `manifest.json`、分离的标准输出 `.log` 与标准错误 `.err.log`、RPC 记录 `.jsonl` 与 PNG，统一派生 `index.html` 与 `junit.xml`。
- 定向选跑映射表与核心用例职责见[核心探针](../../tools/probes/README.md)。

运行时显式选择套件或用例。性能采样与对照的命令、范围和接入见[性能基准](../../tools/probes/README.md#性能基准)。发布用素材通过 `--suite assets` 或明确的用例 ID 获取。[命令日志与素材](../../tools/probes/README.md#命令日志与素材)

探针场景、动作、判定和清理的编写方式见[探针编写指南](probe-authoring.md)。

## 4. 常见故障排查

| 现象 | 排查重点 |
|---|---|
| `Port ... already in use` | 检查是否有上一次异常退出的 `java.exe` 残留占用 `25575 / 25585 / 25586`，清理后再启动 |
| `宿主发布 JAR 未内嵌 kit` 或版本不一致 | 重新执行 `./gradlew.bat build writeProbeArtifact --no-daemon` 更新 `build/probes/artifact.json` |
| `eval_js` 超时断开 | 核对脚本是否在单次 `eval_js` 内执行了 `.join()`、重型资源重载或死循环 |
| 客户端启动即退出 | 检查运行目录下的客户端进程日志、`acceptEula` 配置，以及桌面/OpenGL 会话是否可用 |

## 5. 相关文档

- [核心探针（套件结构与用例矩阵）](../../tools/probes/README.md)
- [开发流程](development.md)
- [仓库工具](../../tools/README.md)
- [UI Kit 宿主接入](../dev/internals/ui-kit-api.md)
