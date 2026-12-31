# 探针使用与诊断指南

探针是实机测试。依据玩法契约或独立夹具预期，对照指定构建收到的实际输入和产生的实际输出，判断功能是否符合预期。日志允许脚本解析；画面由多模态 Agent 亲自打开原图判断。退出码、JUnit、PNG 结构和表单校验只描述机器检查。

## 1. 探针硬规范

1. **确认当轮授权。** 记录授权来源、指定构建与摘要、Loader、客户端和服务端组合、允许与排除的模块、截图及对照采样范围。`describe`、`plan`、`--validate` 等探针命令同样需要当轮明确授权。未授权时只做仓库静态检查或已有产物的离线复核。
2. **未经用户当轮明确许可，严禁撰写任何新探针。** 只能维护已存在探针的必要缺陷；不得新增用例、场景、脚本、夹具、入口或桥接。
3. **冻结生产代码。** 从首轮开始，直至全部停机、离线归因、探针修复、定向补验和批次汇总结束，严禁修改任何生产代码。全程使用同一指定构建，旧版复现或跨构建对照需事先单独授权。
4. **按模块串行。** 记录场景 ID、同档分组和独占原因。启动条件兼容、状态可复位时，在同一存档逐项布景、执行、恢复。重启、缓存隔离和独占素材按各自需要分组。采集实际动作、分端日志、RPC 原文、观察值与原图。
5. **立即停机。** 每次运行无论成功、失败、超时或中断，立即停止本轮客户端、服务端及关联任务。按清单核对 PID、子进程、Windows Job、端口和隔离桌面。回收失败保留所有权线索，暂停后续运行，先处理残留。致命崩溃立即中止整个批次，通知已完成项、未执行项和现场位置。
6. **停机后归因。** 按第 4 节逐项核对输入、实测、原图与独立预期，只修复探针自身问题。生产缺陷留证，等全批结束统一报告。

### 授权入口

正式探针统一从 [`run.py`](../../tools/probes/run.py) 进入。新增场景见[探针编写指南](probe-authoring.md)，模块及套件见[探针工具](../../tools/probes/README.md)。

| 探针入口 | 职责与生命周期 |
| --- | --- |
| `run.py --only / --suite` | 核心功能回归与 Wiki 素材采集，用例由 [`selection.py`](../../tools/probes/probelib/selection.py) 自动发现 |
| `run.py env --init / --show` | 生成或核对 `.local/probes.json` 本地环境配置契约 |
| `run.py loot-injection` | 战利品数据流、GLM、条件兼容、真实抽取与 Lootr 宿主，见[战利品数据流探针](../../tools/probes/loot_injection/README.md) |
| `run.py inspect-tooltips` | 单会话热切双语、真实服务端同步与容器槽位真实悬停 Tooltip 巡检 |
| `run.py benchmark` | 独立性能基准采样与离线同口径对照 |

## 2. 环境准备与快速校验

当轮获准后，按授权范围准备环境。仓库静态门禁 `python tools/checks/check-probes.py` 独立于实机入口。

1. **构建宿主 JAR 与 Manifest**：运行 `./gradlew.bat build writeProbeArtifact --no-daemon` 生成 `build/probes/artifact.json`。
2. **本地探针配置**：运行 `python tools/probes/run.py env --init` 生成 `.local/probes.json`（或复制 [`config.example.json`](../../tools/probes/config.example.json)），接受 Minecraft EULA 后设置 `"acceptEula": true`。需要 AutoJS 时填写 `autojsJar` 与 `rhinoJar` 绝对路径；按需设置 `java`、`heapGib` 与 `sparkJar`。未知配置键会在启动期拒绝。
3. **后台客户端**：Windows 设置 `"background": true` 或传 `--background`，在独立 desktop 内渲染客户端，不抢占主桌面与鼠标。
4. **端口与离线干跑**：游戏端口默认 `25575`，服务端/客户端 AutoJS MCP 端口默认 `25585` / `25586`，三者须互异且空闲。

`plan` 仅展开用例与启动材料。`--validate` 还核对本机环境、端口及指定发布物。下列预检按需选用。

```powershell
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
| 战利品单场景及独立子命令 | `result.json` | 运行根 |
| 战利品多场景 | `batch.json` | 每个场景子目录内的 `result.json` 和原件，见[批次说明](../../tools/probes/loot_injection/README.md) |
| 基准采样、Tooltip 巡检 | `benchmark.json`、`tooltip-report.json` | 各自运行根；Tooltip 截图按语言分目录 |

[发布器](../../tools/probes/probelib/execution.py)在进程收尾后把机器结果与日志索引写入主记录，并派生 `junit.xml` 和 `index.html`。先核对清单中的回收状态及 `cleanupErrors`，再看各用例结果。清理错误在 JUnit 中单列；停机以资源实际释放为准。检查点和执行中的批次索引只用于排障。

- **退出码 `0`**：机器检查未报错，仍需核对 `skipped`、`not_covered` 和待审项；基准 `sampled` 只表示已采样。
- **退出码 `1`**：断言失配（`fail`），根因待查。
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

1. **实机输入与机械检查。** 从 `outcomes` 核对构建、会话和执行范围。逐项查看成功与失败的 `checks`、`assertions`，对照 `actions`、步骤的投递与回执、`expected`、`actual`、RPC 与分端日志区间。按实际物品、键态、坐标、状态变体和世界状态识别输入，区分请求参数与游戏读回。
2. **日志异常。** `triage` 发现告警返回 `1`，无告警返回 `0`；业务断言另查摘要。核对崩溃报告，逐条查看未知 WARN/ERROR、非空 stderr 和 RPC 错误，记录影响与处置。聚类可跨进程，按 `locations` 中的端、PID、阶段与文件回查每次发生的位置。另查会话通知 `sessionNotifications` 和收尾日志 `tailLogs`，识别延迟输出。
3. **逐张读图。** 按 `ui.screenshots[].relative` 打开每一张原图，包括验收帧、失败现场、未绑定的 GUI、各视口、Tooltip 和素材。对照同次输入、语言、业务预期和前后帧，观察可见内容、状态变化、遮挡与裁切。脚本只能核对文件、格式和引用，严禁用脚本断言、OCR 或像素统计代替 Agent 的视觉判断。
4. **缺口。** 缺图、无法辨认或输入不明时保留缺口，写明最小补证动作。诊断图单列，不补足验收帧；不从别的会话借用同名图。

```powershell
python $digest slice $run --step $stepId
python $digest slice $run --file $rpcFile --rpc-id $rpcId
python $digest slice $run --file $logFile --byte-offset $offset --bytes $length
python $digest slice $run --cluster $clusterId --occurrence 1
```

`--file` 从运行根解析，核心用例带会话目录前缀。RPC 序号在各进程内独立递增，按步骤 `rpc` 中的文件和序号成对查询。`--rpc-id` 也可传 `actionId` 查同一动作的多次调用。对照响应原文 `body`、解包值 `decodedValue` 与 `protocolError`，HTTP 200 内仍可能有协议或动作错误。聚类出现序号从 1 开始，也可选 `first` 或 `last`。

以 `scan-take-journal` 为例，按下列顺序分别判断结算、同步和显示。

1. 从首次右键到交付、空目标复扫，每次关联 `inputAction`、投递 `dispatch` 和消费 `receipt`，核对按键、目标、各手结果及前后快照。按端和 PID 比较 tick。
2. 对照交付前后的背包差量、实得累计和新增日志 ID，再查复扫及拍摄后是否追加。按同一 ID 核对按需同步的镜像与活动详情。`journal-restart` 另查新进程初连代次 `0`、首次安装代次 `1`，恢复读回只取新 PID 的日志窗口。
3. 逐帧对照目标状态与准星详情，记录交付后的物品、数量和快照 `born`，把通知叠层、界面自身裁切和数据同步分开判定。确认遮挡时保留现场；需要对照时等通知自然消退。

**通知索引缺口。** Rhino 可能把整值序号和时点写成 `1.0`。按客户端 PID 和 `seq` 核对原始响应；累积返回时，同号内容须一致，记录首见步骤、RPC ID 和字节区间。漏序或冲突列为缺口。离线补证单独保存，原 `evidenceGaps` 随首发记录保留。

### 4.2 提交分项判断

```powershell
$form = '.local/temp/probe-review.json'
python $digest review $run | Out-File -Encoding utf8 -NoClobber $form
# 填写复核表后再提交
python $digest review $run --input $form
python $digest summary $run
```

用[复核工具](../../tools/diagnostics/probe_digest.py)导出表单。填写 `reviewer`，保留 `binding`、全部分项的顺序、`id` 和 `evidence`。分别判断每条必验项、普通断言、原图、告警发现、未知日志的每次出现及 RPC 错误。没有检查或断言时记录用例判断。意外现象填入 `unexpected`。

每张图按 `evidence` 中的路径记录实际输入 `input`、画面所见 `observed`、独立预期 `expected` 和差异 `difference`。相符时具体说明一致之处。未打开的图保留待审；文件缺失或画面不可辨认时记录缺口，不编造所见。

| 分项 `status` | 填写要求 |
| --- | --- |
| `pending` | 尚未查看，保留原项。 |
| `accepted` | 在 `reason` 写明符合预期的依据，异常项说明影响和处置。 |
| `rejected` | 在 `reason` 写明可复核的行为偏差或可见缺陷。 |
| `inconclusive` | 在 `reason` 写明缺口或冲突，在 `next` 填写最小补证步骤。 |

`rejected` 和 `inconclusive` 项填写 `attribution`，其余留空。`reason` 引用实际动作、分端日志或 RPC 位置、关联原图所见和业务契约。`KeyError`、超时、断言失配、崩溃或退出码只定位现象。

[复核工具](../../tools/probes/probelib/review.py)校验分项、文件绑定和填报完整性，按提交的判断汇总。证据完整、所有分项经复核接受、机器检查匹配且执行、清理和发布成功时，`acceptable` 为 `true`。

`review --input` 原子更新主记录的 `review` 和 `acceptable` 并重绘 HTML。重开摘要与 `index.html`，核对分项结论、证据和缺口一致。单独执行 `python $digest refresh $run` 只重绘 HTML；两种操作均保留原始断言、机器退出码和 JUnit。

### 4.3 归因、定向补验和批次交付

- **探针或夹具 `probe`**：确认是布景、输入、取证或预期构造错误时，只改探针。优先用首发 RPC 和日志离线核对。确需补验时核对当轮授权，另开目录，只选未通过或未覆盖的模块、场景或样本变体。记录首发与补验目录、必要前置、补验结果和剩余缺口；严禁重跑已通过项。
- **环境 `environment`**：记录端口、依赖、桌面或进程等具体阻塞及恢复依据。
- **未归因 `unknown`**：证据冲突或不足时保留缺口与下一步。
- **生产缺陷 `production`**：仅在确认真实输入有效、探针链路正确且实际输出违反独立契约后登记为 `rejected`，保留复现条件和原件。

全批结束后按相同根因去重，一次性输出完整生产缺陷报告。逐项列出构建与平台、影响、模块与场景、复现输入、预期和实测差异、日志与原图路径、归因依据。无确认缺陷时明确写明；探针问题、环境阻塞、未归因与未覆盖项分列。中止通知与最终报告分开。

## 5. 常用运行命令

以下为当轮获准后的独立示例，按范围选一条。套件可能重叠，首次执行按需选一个；补验只列未通过 ID。

```powershell
# 仅诊断默认平坦地层、布景回执、通知游标和清场，不触发扫描、笔记或重启
python tools/probes/run.py --background --artifact build/probes/artifact.json --only journal-scene-reset

# 同档串行执行指定用例
python tools/probes/run.py --background --artifact build/probes/artifact.json --only scan-take-journal --only journal-viewport

# 只补日志视口，不重复验收扫描取物
python tools/probes/run.py --background --artifact build/probes/artifact.json --only journal-viewport

# 运行战利品数据流正交复合场景或批次
python tools/probes/run.py loot-injection --background --scenario semantic-matrix
python tools/probes/run.py loot-injection --background --run-dir .local/probes/runs/batch-check --scenario fixture --scenario joint-input

# 仅补指定语言、键态和物品的 Tooltip
python tools/probes/run.py inspect-tooltips --background --artifact build/probes/artifact.json --lang zh_cn --shift down --items specimen_box_filled
```

## 6. 常见故障排查

| 现象 | 排查重点 |
| --- | --- |
| `Port ... already in use` | 按会话清单核对端口与所属 PID，仅回收确认归本轮所有的残留进程 |
| `宿主发布 JAR 未内嵌 kit` 或版本不一致 | 重新执行 `./gradlew.bat build writeProbeArtifact --no-daemon` 更新 `build/probes/artifact.json` |
| `eval_js` 超时断开 | 核对脚本是否在单次 `eval_js` 内执行了 `.join()`、重型资源重载或死循环 |
| 客户端启动即退出 | 先跑 `probe_digest.py summary <run_dir>` 定位日志异常聚类，再核对 `acceptEula` 与桌面/OpenGL 环境 |

## 7. 相关文档

- [探针编写指南](probe-authoring.md)
- [核心探针（套件结构与用例矩阵）](../../tools/probes/README.md)
- [战利品数据流探针](../../tools/probes/loot_injection/README.md)
- [开发流程](development.md)
- [仓库工具](../../tools/README.md)
