# 探针使用与诊断指南

本指南说明探针的授权边界、统一入口、运行产物落点、一页判读顺序及故障排查。新增或修改探针见[探针编写指南](probe-authoring.md)。会话架构、素材入口和选跑矩阵见[探针工具](../../tools/probes/README.md)。

## 1. 探针硬规范

- 已获授权时仅在允许范围内运行，并在完成后如实报告运行范围、产物路径、断言结论、日志异常与覆盖缺口。
- 未经允许，禁止任何使用探针复现旧版现象的行为。探针仅用于修改完成后的测试，以验证修改后的现象是否符合预期
- 测试途中发现会导致崩溃的致命 bug 时，立即停止全部后续工作并向用户报告。
- 探针测试过程中禁止改动生产代码，同一份生产代码环境下，已经通过的探针部分不应该重跑。
- 若运行发现探针的问题，应当立刻修复探针，不应该将探针问题导致的误报当做生产代码的错误。

全部探针均从唯一入口 `tools/probes/run.py` 启动，禁止绕过统一入口直接拼装零散运行目录或跳过结果发布器：

| 探针入口 | 职责与生命周期 |
| --- | --- |
| `run.py --only / --suite` | 核心功能回归与 Wiki 素材采集，用例由 [`selection.py`](../../tools/probes/probelib/selection.py) 自动发现 |
| `run.py env --init / --show` | 生成或核对 `.local/probes.json` 本地环境配置契约 |
| `run.py loot-injection` | 战利品数据流、GLM、条件兼容、真实抽取、Lootr 宿主与 Fabric 节点校验，见[战利品数据流探针](../../tools/probes/loot_injection/README.md) |
| `run.py inspect-tooltips` | 单会话热切双语、真实服务端同步与容器槽位真实悬停 Tooltip 巡检 |
| `run.py benchmark` | 独立性能基准采样与离线同口径对照 |
| `.local/probes/scripts/` | 仅用于一次性临时诊断或定向截图；若需长期保留，按[探针编写指南](probe-authoring.md)收编入主入口 |

### 实机验收原则

1. **真实链路。** 从玩家输入、真实宿主与数据包进入，观察实际开奖、领取、网络回包和活动界面。删除替换核心路径、伪造全局钩子/网络包、或用实现回显自证的步骤，使每个结果都能追溯到真实外部动作。
2. **证据先于结论。** 原始返回值、耗时、分端日志与 stderr、RPC 轨迹、错误内容及前后帧保存在同一运行目录。`PASS` / `FAIL` 仅作索引，每个结论与异常均须附可复核的原始证据链接。
3. **高密度复用，串行收敛。** 同构建、同模组配置尽量共用一次会话，通过正交多池复合 Debug 表与单页只读批量查询在单次调用获取完整信息。禁止把多个弱相关独立任务简单串行拼接在易碎 UI 状态上伪装成高密度调用。

## 2. 环境准备与快速校验

首次在本机运行探针前完成以下步骤：

1. **构建宿主 JAR 与 Manifest**：运行 `./gradlew.bat build writeProbeArtifact --no-daemon` 生成 `build/probes/artifact.json`。
2. **本地探针配置**：运行 `python tools/probes/run.py env --init` 生成 `.local/probes.json`（或复制 [`config.example.json`](../../tools/probes/config.example.json)），接受 Minecraft EULA 后设置 `"acceptEula": true`。需要 AutoJS 时填写 `autojsJar` 与 `rhinoJar` 绝对路径；按需设置 `java`、`heapGib` 与 `sparkJar`。未知配置键会在启动期拒绝。
3. **后台客户端**：Windows 设置 `"background": true` 或传 `--background`，在独立 desktop 内渲染客户端，不抢占主桌面与鼠标。
4. **端口与离线干跑**：游戏端口默认 `25575`，服务端/客户端 AutoJS MCP 端口默认 `25585` / `25586`，三者须互异且空闲。

`plan` 仅展开用例与启动材料。`--validate` 还核对本机环境、端口及指定发布物。以下命令均在游戏 JVM 启动前完成。

```powershell
python tools/checks/check-probes.py
python tools/probes/run.py env --show
python tools/probes/run.py --list
python tools/probes/run.py plan --suite journal-ui
python tools/probes/run.py --validate --only runtime-artifact
python tools/probes/run.py loot-injection --plan
```

## 3. 统一运行产物落点与退出码契约

全部探针入口（常规回归、战利品单场景、多场景批次、`fabric-nodes`、`relics-unified`、`observation`、`observation-mods`、`hosts`、`benchmark`、`inspect-tooltips`）统一经 [`workspace.py`](../../tools/probes/probelib/workspace.py) 在 `.local/probes/runs/<运行目录>/` 下创建尚不存在的新目录：

- 通过 `--run-dir .local/probes/runs/<名称>`（战利品入口同时支持别名 `--output`）显式命名本轮目录；若目标目录已存在，运行器在任何写入或启动前直接拒绝并保持原目录不变。
- `loot-injection --scenario` 在 `--plan` 与真实执行阶段共用重名预检，重复具名场景立即返回非零诊断，不建目录、不启动 Gradle/JVM。
- 单次会话终态由 [`execution.py`](../../tools/probes/probelib/execution.py) 的共享发布逻辑（核心入口 `finalize_run`、专项 `ExecutionResult`）经同目录临时文件原子替换写入主记录（`probe-run.json`、`result.json`、`batch.json`、`benchmark.json` 或 `tooltip-report.json`），同时保存 `manifest.json`、分端 `.log` / `.err.log`、精简请求摘要的 RPC `.jsonl` 与 PNG，并派生固定四块式 `index.html` 与规范 `junit.xml`。
- 多场景批次在初始化后立即写入 `batch.json`，每完成或阻断一项即原子更新索引与相对链接；遇工具错误中断时，未跑尾项记录为 `status="skipped"`、`executed=false` 及原因，并在 JUnit 中准确输出 `<skipped>`。

退出码与可验收性契约：

- **`0`**：选定用例无 `fail` 且无 `error`（可能含 `skipped` / `not_covered`）。**退出码 `0` 不等于全部具备有效证据，存在必验覆盖缺口（`acceptable: false`）时不可直接结案。**
- **`1`**：发生业务断言失败（`fail`）。
- **`2`**：发生配置、准备、重名/目录冲突、MCP 协议、采集、报告生成或清理错误（`error`）。当业务失败与清理错误并存时，机器退出码保持 `2`，同时在 `primaryStatus` / `primaryFailure` 完整保留首发业务失败。

## 4. 一页判读顺序与专用解析工具

审查任何一次探针运行产物时，按固定四块顺序核对，区分**结构化校验输出、分端运行日志、玩家界面截图**各自不可替代的分工：

1. **改动结果**：先核对输入清单、独立预期、实际值、精确差异字段路径与正式动作链；确认结论来自真实运行输出而非自证常量。
2. **日志异常**：核对分端日志与 stderr 的顺序扫描结果（未知 `WARN`/`ERROR` 置顶并附文件、行号与字节偏移；已知环境噪音折叠但保留原文；跨重载代次或重启的日志不串接到同一动作）。未知 `ERROR` 不自动改为业务失败，但必须逐条确认根因。
3. **玩家界面**：按动作核对前后帧截图、元数据及可自动判定的文本/布局硬约束（未翻译键、未替换占位符、内部枚举与普通模式技术 ID 泄漏）；视觉美观、文案自然度与交互易发现性保持人工复核，不以 PNG 存在替代审阅。
4. **缺口**：分列未执行（`skipped`）、不可适用/未覆盖（`not_covered` / `blocked`）、证据中断（缺目标/缺 Tooltip/缺日志/崩溃报告）与清理错误（`cleanupErrors`）。

### Agent 专用机械解析工具（避免读取大日志撑爆上下文）

Agent 核对运行产物时，优先调用 [`tools/diagnostics/probe_digest.py`](../../tools/diagnostics/probe_digest.py) 获取紧凑摘要，再按需凭字节偏移或聚类 ID 拉取最小切片，避免直接整份读取原始 `.log` 或 `.jsonl`：

```powershell
# 输出单屏四块摘要（含状态、差异路径、未知异常聚类与字节区间、截图元数据与缺口）
python tools/diagnostics/probe_digest.py summary .local/probes/runs/<run_dir>

# 隐性异常与假绿灯快筛（检出退出码 0 旁潜伏的 ERROR、缺卡、文本告警、缺口或崩溃返回 1）
python tools/diagnostics/probe_digest.py triage .local/probes/runs/<run_dir>

# 按聚类 ID、精确字节偏移或 RPC 序号拉取最小原文切片（自动解包嵌套 JSONL）
python tools/diagnostics/probe_digest.py slice .local/probes/runs/<run_dir> --cluster <cluster_id>
python tools/diagnostics/probe_digest.py slice .local/probes/runs/<run_dir> --file <rel> --byte-offset <off> --bytes <len>
python tools/diagnostics/probe_digest.py slice .local/probes/runs/<run_dir> --rpc-id <id_or_action>
```

## 5. 常用运行命令

```powershell
# 运行指定核心用例或共享会话的笔记 UI 集合
python tools/probes/run.py --background --artifact build/probes/artifact.json --only scan-take-journal --only journal-viewport
python tools/probes/run.py --background --artifact build/probes/artifact.json --suite journal-ui
python tools/probes/run.py --background --artifact build/probes/artifact.json --suite core
python tools/probes/run.py --background --artifact build/probes/artifact.json --suite all

# 运行战利品数据流正交复合场景或批次
python tools/probes/run.py loot-injection --background --scenario semantic-matrix
python tools/probes/run.py loot-injection --background --run-dir .local/probes/runs/batch-check --scenario fixture --scenario joint-input

# 单会话双语 Tooltip 巡检
python tools/probes/run.py inspect-tooltips --background --artifact build/probes/artifact.json --lang both
```

## 6. 常见故障排查

| 现象 | 排查重点 |
| --- | --- |
| `Port ... already in use` | 检查是否有上一次异常退出的 `java.exe` 残留占用 `25575 / 25585 / 25586` |
| `宿主发布 JAR 未内嵌 kit` 或版本不一致 | 重新执行 `./gradlew.bat build writeProbeArtifact --no-daemon` 更新 `build/probes/artifact.json` |
| `eval_js` 超时断开 | 核对脚本是否在单次 `eval_js` 内执行了 `.join()`、重型资源重载或死循环 |
| 客户端启动即退出 | 先跑 `probe_digest.py summary <run_dir>` 定位日志异常聚类，再核对 `acceptEula` 与桌面/OpenGL 环境 |

## 7. 相关文档

- [探针编写指南](probe-authoring.md)
- [核心探针（套件结构与用例矩阵）](../../tools/probes/README.md)
- [战利品数据流探针](../../tools/probes/loot_injection/README.md)
- [开发流程](development.md)
- [仓库工具](../../tools/README.md)
