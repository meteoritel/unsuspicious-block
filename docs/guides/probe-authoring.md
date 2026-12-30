# 探针编写指南

新增或修改探针时，按本指南先完成立项准入设计与高密度结构规划，再按标准骨架实现。执行权限由仓库根目录 `AGENTS.md` 的「探针调用授权」规定；统一入口、产物落点与判读顺序见[探针使用与诊断指南](probes.md)。

## 1. 立项准入卡与高密度单次调用设计

动手写任何新探针前，先填写下列准入卡并核对是否可复用既有复合表或共享会话：

| 准入项 | 要求 |
| --- | --- |
| **独有风险** | 能捕获哪类现有探针无法覆盖的真实回归？ |
| **已有覆盖与承接** | 是否与既有探针或复合表重叠？能否作为一个正交池并入已有复合 Debug 表？ |
| **真实入口** | 触发路径必须经过真实玩家输入、正式宿主、数据包/配置重载、真实网络包或活动 Screen |
| **独立预期** | 预期来自玩法契约、夹具数学推导或另一路径获取的真实游戏观察，严禁由被测输出动态派生自身预期 |
| **关键反例** | 明确一个必然令必验项 `actual` 失配的生产 bug |
| **单次调用高密度方案** | 明确采用的复用机制（正交多池复合 Debug 表、共享只读世界状态、同页单次批量只读读回或单会话状态机） |
| **解析接入与观察证据** | 明确落盘产物、截图与结构化日志标记，确保 `tools/diagnostics/probe_digest.py` 可直接机械摘要 |
| **成本与适用范围** | 声明所需启动端、`own_world` 原因、外部模组依赖及明确未覆盖边界 |

### 设计红线（静态门禁与评审同步把关）

- **拒绝无意义校验**：不接受带着答案写过滤谓词、变量自比、空集合永真断言、`bool(result.get("passed"))` 自证汇总、反射构造包私有对象内存单测、覆盖全局钩子伪造按键/网络回包、或复制生产排版公式的白盒几何镜像。
- **拒绝伪高密度串行拼接**：高密度复用指在单次加载与单次读回内正交覆盖多维度（如 `ui_matrix` / `ui_glm_matrix` / `semantic-matrix` 的正交多池复合表、或同页批量读回），严禁将多个弱相关独立任务线性硬塞进同一易碎 UI 状态里伪装成「单次调用」。
- **临时诊断不默认升格**：`.local/probes/scripts/` 中的一次性脚本仅用于排查现场；除非能通过上述准入卡并迁入统一入口与 `ExecutionResult`，否则不升格为常驻用例。修夹具时保留原失败记录与独立修正依据。

### 个人态复合夹具示例

将公共基线、功能槽、装饰槽负例和玩家覆盖开关放在互不冲突的物品池中。夹具修改器直接读取 Curios / Trinkets 的原生槽位信息，独立于宿主的 `Services.ACCESSORY`。同一双端会话依次检查未佩戴、装饰槽、功能槽和界面切换，再恢复个人覆盖。

## 2. 按观察面选择底座与统一落点

[`@probe`](../../tools/probes/probelib/definition.py) 把用例函数和声明绑定为 `ProbeSpec`。[目录加载器](../../tools/probes/probelib/selection.py) 自动收集 `probelib/*_cases.py` 中本模块定义的用例。新增普通用例只需在现有用例模块内声明，或从脚手架创建新模块。共享操作放入场景模块，供用例和基准共同调用。

### 获授权后使用编写命令

```powershell
python tools/probes/run.py describe ui-form-bodies
python tools/probes/run.py new journal-retention --preset journal-ui
python tools/probes/run.py lint journal-retention
python tools/probes/run.py plan --only journal-retention
```

1. 先用 `describe` 查找相近用例的源码、必验项与依赖。创建模块时按观察面选择 `server`、`client-server`、`journal-ui`、`command` 或 `asset`。需要新增 JS 时可加 `--with-script`。已有路径会被拒绝。
2. 将草稿中的 `...` 替换成真实用途、独立预期、观察来源和操作。用例 ID 使用短横线分隔的小写名称。普通用例省略 `order`，按 ID 稳定排列。已有套件使用 `suites` 声明成员关系。
3. `lint` 检查当前用例的草稿、必验项引用和可静态解析的分端调用。`plan` 展开分组、夹具和各端脚本，均可离线使用。完整门禁还检查套件合并后的重复导出、JS 引用和桥接契约。

### 观察面与底座

| 观察面 | 接入点 |
| --- | --- |
| 命令回执、方块和实体条件 | 用 `ServerConsole` 向专用服务端投递命令并读日志，声明 `autojs=()`。[命令用例](../../tools/probes/probelib/command_cases.py) |
| 游戏对象、玩家交互、双端同步或活动 UI | 使用 `case.client` / `case.server` 与共享场景模块，通过 `ScriptModule` 声明所需 JS 模块。[双端用例](../../tools/probes/probelib/journal_cases.py) |
| GLM、战利品语义规则、真实抽取与概率对照 | 优先并入正交复合表，独立场景用 `new <id> --preset loot-scenario` 创建并填写 `launch` 和 `tables`，复用共用会话与分页读回。[战利品探针](../../tools/probes/loot_injection/README.md) |

## 3. 搭建稳定场景

1. **固定目标**：简单场景用固定维度与坐标；依赖自然结构或群系时用隔离世界或固定种子定位，将坐标与环境写入观察记录。
2. **加载后施工与夹具包**：固定布景写入 `tools/probes/datapack/` 的 `.mcfunction`，用具名 `FixtureBundle` 定义夹具组并在 `LaunchNeeds.fixtures` 中解析为路径元组；目录导入时校验夹具文件存在性。主世界 AutoJS 场景通过 `load_area` 等待区块加载，经 `build_scene` 施工，并用 `require_blocks` 或只读查询核对关键状态。[夹具组](../../tools/probes/probelib/fixtures.py) · [共享场景模块](../../tools/probes/probelib/scenes.py)
3. **安全落地与稳定确认**：先铺支撑面并清空站位，再调用 `move_player` 核对维度、坐标、朝向、着地与生命；双端场景等待客户端同步、手持物与准星命中后再投递交互。

## 4. 动作、证据与清理

### 4.1 声明步骤和独立预期

把 `Check` 定义在用例旁，`required`、`case.step` 和判定引用同一个对象。一个必验项可关联多个步骤，最终判定一次。显式传入 `actions` 时使用动作发生时保存的 ID。只读观察也可用 `case.step(label=..., purpose='observation')` 单独记录。

[扫描取物用例](../../tools/probes/probelib/journal_cases.py)把状态采样、右键和拍摄放在同一步。`frames` 声明必看帧名，`case.screenshot` 用同名参数采集。帧须属于声明它的步骤。

```python
with case.step(SCAN_FIRST, SCAN_FIRST_HUD, label='首次右键', frames=('first-hud',)) as first:
    scanned = use_sand(case, first, SCAN_TABLE, before, scanned=False)
    check_scan(case, before, scanned, signature)
    case.check(SCAN_FIRST, (scanned['loot'], scanned['pending']), (1, True))
    targets = _scan_hud(case, first)
    case.screenshot('first-hud')
    case.check(SCAN_FIRST_HUD, targets, [dict(pos=SCAN_POS, id=item, count=1)])
```

[Case](../../tools/probes/probelib/cases.py)以运行目录、会话、用例和序号标识步骤与动作。把前后读回写入步骤，轮询时更新最后一次实际值。区分完成观察但无命中与待查目标缺失，后者明确失败或登记缺口。用 `case.finding` 登记发现，用 `case.artifact` 关联会话内的相对路径。

### 4.2 区分投递、接收与生效

- **投递。** 有副作用的表达式用 `case.action(side, expression, path=...)`，控制台用 `case.commands(...)`。步骤 `purpose` 区分布景、被测操作、观察与清理，动作 `path` 区分桥接、按键和 Screen 事件。AutoJS 超时后只查询同一端的原动作；结果不明就停止，不重发副作用。
- **接收。** [扫描场景](../../tools/probes/probelib/journal_scenes.py)以 `client-use-key` 投递使用键，`inputAction` 关联 `dispatch` 与 `receipt`。客户端只保留最近一次使用键回执，下一次输入前须读完本次按键绑定、目标和各手处理结果。带 `actionId` 的只读查询可以直接返回观察值。F2 和打开笔记使用 `client-key`。
- **生效。** 分端记录 PID、脚本代次和 tick，在同一端比较时间顺序。取物按背包差量、实得累计和新增日志身份核对，把首扫完成奖励与取物收益分开。复扫空目标须同时具备消费回执与无重复收益的读回。客户端镜像和画面分别复核。

### 4.3 按会话装配与收尾

1. **装配脚本。** 在 `LaunchNeeds.modules` 中用 `ScriptModule` 声明端和文件。`Runtime` 在启动、重启和 `case.reload_resources()` 后按清单安装脚本。大型逻辑放入 `scripts/`，由 Python 传 JSON 参数。脚本通过 `Probe` 调用探针桥接的公开静态操作；宿主接口变化时适配桥接，禁止脚本直接加载生产类型。
2. **批量读回。** 由桥接在同一代次读取整页槽位和活动布局，如 `JournalUiProbe#gridPageBatch`。直接使用活动节点坐标，避免逐格 RPC 和复制生产排版公式。
3. **登记恢复。** 改动场景前调用 `case.own_scene()`，额外恢复动作交给 `case.defer(side, expression)` 逆序执行。重置笔记表用 `case.reset_table(table, reset_after=True)`，等待客户端自然同步；需要同一会话后续用例复用真实记录时显式传 `reset_after=False`。
4. **保留现场。** 核心用例在清理前尝试拍摄失败现场并保存检查点。诊断帧单列，截图、通知、日志或检查点采证中断记入 `evidenceGaps`，保留首发错误。
5. **划清清理责任。** 共享会话的 `case.cleanup()` 只恢复用例现场，运行器在会话结束后关闭进程。由 `Case` 独占会话的专项在 `finally` 调用 `case.close_session()`，即使恢复现场出错也回收进程。恢复与回收错误统一写入记录的 `cleanupErrors`。
6. **发布终态。** 专项用 [workspace.py](../../tools/probes/probelib/workspace.py) 解析目录，在记录中显式写入整项 `status`（普通成功为 `pass`，基准采样成功为 `sampled`），收尾后调用 `ExecutionResult.finish(error)`；核心与批次用 `finalize_run`。[发布器](../../tools/probes/probelib/execution.py)从记录读取清理错误，统一处理 HTML、JUnit 和专项 Markdown 写入失败。

## 5. 静态门禁与验证交付

提交前使用仓库静态检查。该入口包含探针门禁。

```powershell
python tools/checks/check-all.py
```

静态门禁通过后，用临时输入副本核对反例与证据缺口。实机验证需当轮授权；按[离线复核与写回](probes.md#4-离线复核与写回)检查运行产物，确认摘要与 HTML 中的分项判断和原件一致。
