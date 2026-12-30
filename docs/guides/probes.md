# 探针使用与诊断指南

本指南说明探针的授权边界、统一入口、运行产物落点、一页判读顺序及故障排查。新增或修改探针见[探针编写指南](probe-authoring.md)。会话架构、素材入口和选跑矩阵见[探针工具](../../tools/probes/README.md)。

## 1. 探针硬规范

- **当轮授权。** Agent 调用探针前，先按仓库根目录 `AGENTS.md` 核对本轮允许的平台、用例和截图范围。`describe`、`plan`、`--validate` 等预检也在此范围内。未获授权时只做仓库静态检查和已有产物的离线复核。
- **限定构建。** 仅验证修改后的指定构建；未经允许禁止用探针复现旧版现象。实机期间冻结生产代码，同一构建已通过的部分不重跑。
- **处理失败。** 发现会导致崩溃的致命问题时，立即停止全部后续工作并向用户报告。探针故障与生产缺陷分开记录；保留原始证据，立即修复探针，仅补跑授权范围内受影响且未通过的部分。
- **交付证据。** 列明运行范围、产物路径、断言结果、日志异常和未覆盖项。Agent 直接打开原图复核可见缺陷；操作手感和审美偏好由用户判断。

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

## 3. 运行目录与机器结果

每次实机运行使用 `.local/probes/runs/` 下的新目录。可通过 `--run-dir` 指定尚不存在的路径；[目录校验](../../tools/probes/probelib/workspace.py)拒绝越界和复用已有目录。

| 入口 | 运行根的主记录 | 证据位置 |
| --- | --- | --- |
| 核心回归与素材 | `probe-run.json` | 按编号区分会话，同名截图按会话和语言定位 |
| 战利品单场景及独立子命令 | `result.json` | 运行根；Fabric 节点用 `mods.json` 标识构建 |
| 战利品多场景 | `batch.json` | 每个场景子目录内的 `result.json` 和原件，见[批次说明](../../tools/probes/loot_injection/README.md) |
| 基准采样、Tooltip 巡检 | `benchmark.json`、`tooltip-report.json` | 各自运行根；Tooltip 截图按语言分目录 |

进程收尾后，[发布器](../../tools/probes/probelib/execution.py)把机器结果与日志索引一同写入主记录，并派生 `junit.xml` 和 `index.html`。JSON 通过同目录临时文件原子替换。清理前后的检查点和执行中的批次索引用于排障，完整发布后才能提交复核。

- **退出码 `0`**：没有业务失败或工具错误。可能存在 `skipped`、`not_covered` 或待审项；基准的 `sampled` 表示已采样。
- **退出码 `1`**：业务断言失败（`fail`）。
- **退出码 `2`**：配置、准备、协议、采集、清理或发布出错（`error`）。清理和发布失败时分别查 `cleanupErrors` 和 `reportError`，首发判定与原因保存在 `primaryStatus` / `primaryFailure`。

用例的 `execution` 记录执行情况（`completed`、`error`、`skipped`），`mechanical` 记录检查结果（`matched`、`mismatched`、`missing`）。原始 `expected`、`actual` 和退出码随机器结果保留。重开摘要时对照 `review.integrity`（`complete` 或 `missing`）、`review.status` 和分项依据。

## 4. 离线复核与写回

以下命令只处理已有运行产物。示例使用 PowerShell 7，把 `$run` 换成本次目录，切片参数取自摘要或步骤。复核表保存在 `.local/temp/`，为每次导出选择未占用的文件名。

### 4.1 从摘要定位原件

```powershell
$run = '.local/probes/runs/<运行目录>'
$digest = 'tools/diagnostics/probe_digest.py'
python $digest summary $run
python $digest summary $run --format json --include-noise
python $digest triage $run
```

1. **改动结果。** 从 `outcomes` 核对运行、构建、会话、首发错误、必验项和普通断言。按完整步骤 ID 查看动作、前后状态、通知、帧和分端日志区间。
2. **日志异常。** `triage` 发现告警返回 `1`，无告警返回 `0`；业务断言另查摘要。核对崩溃报告，逐条查看未知 WARN/ERROR、非空 stderr 和 RPC 错误，记录影响与处置。聚类可跨进程，按 `locations` 中的端、PID、阶段与文件回查每次发生的位置。另查会话通知 `sessionNotifications` 和收尾日志 `tailLogs`，识别延迟输出。
3. **玩家界面。** 按 `ui.screenshots[].relative` 从运行根逐张打开必看原图，对照步骤、语言、来源和用途检查内容、遮挡、裁切与状态变化。缺图登记缺口，禁止借用其他会话同名图、用诊断帧顶替验收帧，或用取色、像素统计等脚本代替视觉判断。
4. **缺口。** 对照 `outcomes.gaps`、清理错误和发布错误，区分未执行、未覆盖、输入不明与证据缺失。记录最小补证动作。

```powershell
python $digest slice $run --step $stepId
python $digest slice $run --file $rpcFile --rpc-id $rpcId
python $digest slice $run --file $logFile --byte-offset $offset --bytes $length
python $digest slice $run --cluster $clusterId --occurrence 1
```

`--file` 从运行根解析，核心用例带会话目录前缀。RPC 序号在各进程内独立递增，按步骤 `rpc` 中的文件和序号成对查询。`--rpc-id` 也可传 `actionId` 查同一动作的多次调用。对照响应原文 `body`、解包值 `decodedValue` 与 `protocolError`，HTTP 200 内仍可能有协议或动作错误。聚类出现序号从 1 开始，也可选 `first` 或 `last`。

以 `scan-take-journal` 为例，先从“首次右键”查投递 `dispatch` 和游戏消费 `receipt`，核对同一动作、按键、命中目标和各手结果。再对照副手交付与空目标复扫的背包、实得累计和新增日志 ID，分别判定服务端结算、客户端笔记镜像及实际画面。若铁锭到账但首扫 HUD 遮挡准星，应保留结算通过的判断，单独拒绝该帧。`journal-restart` 按重启前后两组 PID 查日志和脚本安装，再按同一日志 ID 核对恢复详情。

### 4.2 提交分项判断

```powershell
$form = '.local/temp/probe-review.json'
python $digest review $run | Out-File -Encoding utf8 -NoClobber $form
# 填写复核表后再提交
python $digest review $run --input $form
python $digest summary $run
```

[复核工具](../../tools/diagnostics/probe_digest.py)导出空白模板或已有分项。填写 `reviewer`，保留 `binding`、全部分项及顺序、`id` 和 `evidence`。逐项处理必验项（无检查项时审用例）、非诊断帧、告警发现、未知日志的每次出现和 RPC 错误。意外现象写入 `unexpected` 字符串列表。

| 分项 `status` | 填写要求 |
| --- | --- |
| `pending` | 尚未查看，保留原项。 |
| `accepted` | 在 `reason` 写明符合预期的依据，异常项说明影响和处置。 |
| `rejected` | 在 `reason` 写明可复核的行为偏差或可见缺陷。 |
| `inconclusive` | 在 `reason` 写明缺口或冲突，在 `next` 填写最小补证步骤。 |

[复核判定](../../tools/probes/probelib/review.py)绑定运行、各会话构建、机器字段及原始证据文件。提交时重新校验绑定与分项引用；证据变化时恢复原件，保留原始读回。明确拒绝优先显示，其他缺口并列保留。只有证据完整、分项全通过、机器检查匹配且执行、清理和发布成功，`acceptable` 才为 `true`。

`review --input` 原子更新主记录的 `review` 和 `acceptable` 并重绘 HTML。重开摘要与 `index.html`，核对分项结论、证据和缺口一致。单独执行 `python $digest refresh $run` 只重绘 HTML；两种操作均保留原始断言、机器退出码和 JUnit。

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
