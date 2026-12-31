# 探针编写指南

探针通过实际游戏输入观察功能行为。执行前按[探针使用指南](probes.md)核对当轮授权、生产冻结和证据要求。未经用户当轮明确许可，严禁撰写任何新探针，包括用例、场景、脚本、夹具、入口和桥接。

## 1. 按业务目标拆分场景

- **可单选。** 一个模块有独立 ID、布景、观察面和恢复动作。可独立判断的业务目标分别注册，不用一个总断言包住多段任务。必验项在运行前声明，后段失败仍能识别已完成项。
- **同档串行。** 相同启动条件、能恢复现场的模块共享存档。先检查前置状态，缺失时只执行必要布景，标为 `setup`。例如日志视口可复用取物记录；冷启动只需生成可读日志，不重复验收交付和空目标复扫。重启、动态包冲突或缓存污染需要独立世界时声明原因。
- **真实输入。** 经玩家按键、实际宿主、重载、网络或活动 Screen 触发。记录命令参数与游戏同次读回；物品、键态或目标不符时登记缺口，不能按请求值给输出贴标签。
- **独立预期。** 用玩法契约、固定夹具推导或独立路径读回说明预期。明确什么实际结果构成偏差。禁止从被测输出生成答案、伪造按键或回包、复制生产布局公式或以自身汇总作断言。
- **复用读回。** 互不干扰的条件可共享复合表，同页数据批量读取。夹具字段与顺序变体在启动前校验；契约错误归探针，保留原始失败依据。

### 个人态复合夹具示例

将公共基线、功能槽、装饰槽负例和玩家覆盖开关放在互不冲突的物品池中。夹具修改器直接读取 Curios / Trinkets 的原生槽位信息，独立于宿主的 `Services.ACCESSORY`。同一双端会话依次检查未佩戴、装饰槽、功能槽和界面切换，再恢复个人覆盖。

## 2. 按观察面选择底座与统一落点

[`@probe`](../../tools/probes/probelib/definition.py) 把用例函数和声明绑定为 `ProbeSpec`。[目录加载器](../../tools/probes/probelib/selection.py) 自动收集 `probelib/*_cases.py` 中本模块定义的用例。新增普通用例只需在现有用例模块内声明，或从脚手架创建新模块。共享操作放入场景模块，供用例和基准共同调用。

### 获授权后使用编写命令

```powershell
python tools/probes/run.py describe ui-log-retention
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
| 命令回执、方块和实体条件 | 用 `ServerConsole` 向专用服务端投递命令并读日志，声明 `autojs=()`。 |
| 游戏对象、玩家交互、双端同步或活动 UI | 使用 `case.client` / `case.server` 与共享场景模块，通过 `ScriptModule` 声明所需 JS 模块。[双端用例](../../tools/probes/probelib/journal_cases.py) |
| GLM、战利品语义规则、真实抽取与概率对照 | 优先并入正交复合表，独立场景用 `new <id> --preset loot-scenario` 创建并填写 `launch` 和 `tables`，复用共用会话与分页读回。[战利品探针](../../tools/probes/loot_injection/README.md) |

## 3. 搭建稳定场景

1. **固定目标**：简单场景用固定维度与坐标；依赖自然结构或群系时用隔离世界或固定种子定位，将坐标与环境写入观察记录。
2. **加载后施工与夹具包**：固定布景写入 `tools/probes/datapack/` 的 `.mcfunction`，用具名 `FixtureBundle` 定义夹具组并在 `LaunchNeeds.fixtures` 中解析为路径元组；目录导入时校验夹具文件存在性。主世界 AutoJS 场景通过 `load_area` 等待区块加载，经 `build_scene` 施工，并用 `require_blocks` 或只读查询核对关键状态。[夹具组](../../tools/probes/probelib/fixtures.py) · [共享场景模块](../../tools/probes/probelib/scenes.py)
3. **安全落地与稳定确认**：先铺支撑面并清空站位，再调用 `move_player` 核对维度、坐标、朝向、着地与生命；双端场景等待客户端同步、手持物与准星命中后再投递交互。

## 4. 动作、证据与清理

### 4.1 声明步骤和独立预期

把 `Check` 定义在用例旁，`required`、`case.step` 和判定引用同一个对象。一个必验项可关联多个步骤，最终判定一次。显式传入 `actions` 时使用动作发生时保存的 ID。只读观察也可用 `case.step(label=..., purpose='observation')` 单独记录。

[扫描取物用例](../../tools/probes/probelib/journal_cases.py)把状态采样、右键和拍摄放在同一步。`frames` 提前声明必看帧，`case.screenshot` 用同名参数采集。多视口、语言和状态变体分别命名，缺少任一必看帧都保留缺口。

```python
with case.step(SCAN_FIRST, SCAN_FIRST_HUD, label='首次右键', frames=('first-hud',)) as first:
    scanned = use_sand(case, first, SCAN_TABLE, before, scanned=False)
    check_scan(case, before, scanned, signature)
    case.check(SCAN_FIRST, (scanned['loot'], scanned['pending']), (1, True))
    targets = _scan_hud(case, first)
    case.screenshot('first-hud')
    case.check(SCAN_FIRST_HUD, targets, [dict(pos=SCAN_POS, id=item, count=1)])
```

[Case](../../tools/probes/probelib/cases.py)用运行目录、会话、用例和序号标识步骤与动作。步骤保留前后读回和轮询的最后实际值。未命中与没有完成观察分开记录。`case.finding` 登记发现，`case.artifact` 关联会话内的相对路径。

独立调用 `case.screenshot` 会建立观察步骤。直接采集的专项和素材原图登记相对路径、`purpose`（`acceptance` 或 `asset`）与实际采集 `actionId`。未绑定图片仅供诊断。功能截图保留自然通知与遮挡，需对照时等通知自然消退后另拍；仅干净素材可主动清通知。所有画面交给多模态 Agent 逐张查看。

### 4.2 区分投递、接收与生效

- **投递。** 有副作用的表达式用 `case.action(side, expression, path=...)`，控制台用 `case.commands(...)`。步骤 `purpose` 区分布景、被测操作、观察与清理，动作 `path` 区分桥接、按键和 Screen 事件。AutoJS 超时后只查询同一端的原动作；结果不明就停止，不重发副作用。
- **接收。** [扫描场景](../../tools/probes/probelib/journal_scenes.py)以 `client-use-key` 投递使用键，`inputAction` 关联 `dispatch` 与 `receipt`。客户端只保留最近一次使用键回执，下一次输入前须读完本次按键绑定、目标和各手处理结果。带 `actionId` 的只读查询可以直接返回观察值。F2 和打开笔记使用 `client-key`。
- **生效。** 分端记录 PID、脚本代次和 tick，在同一端比较时间顺序。取物按背包差量、实得累计和新增日志身份核对，把首扫完成奖励与取物收益分开。复扫空目标须同时具备消费回执与无重复收益的读回。客户端镜像和画面分别复核。

### 4.3 按会话装配与收尾

1. **装配脚本。** 在 `LaunchNeeds.modules` 中用 `ScriptModule` 声明端和文件。`Runtime` 在启动、重启和 `case.reload_resources()` 后按清单安装脚本。大型逻辑放入 `scripts/`，由 Python 传 JSON 参数。脚本通过 `Probe` 调用探针桥接的公开静态操作；宿主接口变化时适配桥接，禁止脚本直接加载生产类型。
2. **批量读回。** 由桥接在同一代次读取整页槽位和活动布局，如 `JournalUiProbe#gridPageBatch`。直接使用活动节点坐标，避免逐格 RPC 和复制生产排版公式。
3. **登记恢复。** 改动场景前调用 `case.own_scene()`，额外恢复动作交给 `case.defer(side, expression)` 逆序执行。重置笔记表用 `case.reset_table(table, reset_after=True)`，等待客户端自然同步；需要同一会话后续用例复用真实记录时显式传 `reset_after=False`。
4. **保留现场。** 核心用例在清理前尝试拍摄失败现场并保存检查点。诊断帧单列，截图、通知、日志或检查点采证中断记入 `evidenceGaps`，保留首发错误。
5. **恢复与停机。** 共享会话每例用 `case.cleanup()` 恢复现场。独占会话的专项在 `finally` 调用 `case.close_session()`。场景恢复失败时停止后续调度。`Runtime.close()` 独立回收各端和隔离桌面，记录 `cleanupErrors` 后再传播中断。
6. **发布机器记录。** 用 [workspace.py](../../tools/probes/probelib/workspace.py) 解析目录。专项在回收后用 `ExecutionResult.finish(error)`，核心与批次用 `finalize_run`。[发布器](../../tools/probes/probelib/execution.py)保留首发错误，清理或发布失败单独报告，业务判断由停机后的证据复核给出。

## 5. 静态门禁与验证交付

提交前使用仓库静态检查。该入口包含探针门禁。

```powershell
python tools/checks/check-all.py
```

静态门禁通过后，用临时输入副本核对反例与证据缺口。实机验证需当轮授权；按[离线复核与写回](probes.md#4-离线复核与写回)检查运行产物，确认摘要与 HTML 中的分项判断和原件一致。
