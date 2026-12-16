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

### 个人态（Personal Context）探针初始结构模板

后续落地个人态版本化探针时，直接采用正交复合表 + 单会话状态机结构，避免仓内孤儿夹具与本机临时脚本分叉：

1. 在隔离数据包布置单张正交个人态复合 Debug 表，将「公共无条件基线」「真实功能槽激活」「装饰槽负例」「玩家覆盖开关对照」分别落在互不冲突的物品池。
2. 夹具修改器直接读取第三方槽位模组（Curios / Trinkets）的原生 API，不调用宿主自身 `Services.ACCESSORY`，杜绝同源循环盲区。
3. 在同一共享双端会话内按「未佩戴 → 真实佩戴至装饰槽（负例不触发）→ 真实佩戴至功能槽（正例触发）→ 界面切换/恢复个人覆盖」顺序完成校验，统一经 `tools/probes/run.py` 入口进入，经 `ExecutionResult` 落盘 `.local/probes/runs/<run_name>/` 并输出四块式报告与 `probe_digest.py` 摘要。

## 2. 按观察面选择底座与统一落点

`Runtime` 持有隔离会话、进程、清单与声明的脚本模块，`Case` 编排动作、判定与清理，[`execution.py`](../../tools/probes/probelib/execution.py) 统一负责原子发布终态 JSON 与四块式报告（核心入口使用 `finalize_run`，专项入口使用 `ExecutionResult`）。所有新入口必须通过 [`workspace.py`](../../tools/probes/probelib/workspace.py) 解析运行目录。探针定义与用例函数同处于所属的 `probelib/*_cases.py` 模块导出的 `PROBES`（键为探针 ID，值为 [`ProbeSpec`](../../tools/probes/probelib/definition.py)）；[`selection.py`](../../tools/probes/probelib/selection.py) 只聚合各模块定义、校验目录并派生套件与会话计划，不再手工维护 `CASES` 登记表。

| 观察面 | 接入点 |
| --- | --- |
| 命令回执、方块和实体条件 | 用 `ServerConsole` 向专用服务端投递命令并读日志，声明 `autojs=()`。[命令用例](../../tools/probes/probelib/command_cases.py) |
| 游戏对象、玩家交互、双端同步或活动 UI | 在所属 `*_cases.py` 模块的 `PROBES` 中声明 `ProbeSpec`，使用 `case.client` / `case.server` 与共享场景模块，通过 `ScriptModule` 声明所需 JS 模块。[双端用例](../../tools/probes/probelib/journal_cases.py) |
| GLM、战利品语义规则、真实抽取与概率对照 | 优先并入正交复合表或在 `loot_injection/scenarios.py` 登记具名场景，复用共用会话与分页读回。[战利品探针](../../tools/probes/loot_injection/README.md) |

## 3. 搭建稳定场景

1. **固定目标**：简单场景用固定维度与坐标；依赖自然结构或群系时用隔离世界或固定种子定位，将坐标与环境写入观察记录。
2. **加载后施工与夹具包**：固定布景写入 `tools/probes/datapack/` 的 `.mcfunction`，用具名 `FixtureBundle` 定义夹具组并在 `LaunchNeeds.fixtures` 中解析为路径元组；目录导入时校验夹具文件存在性。主世界 AutoJS 场景通过 `load_area` 等待区块加载，经 `build_scene` 施工，并用 `require_blocks` 或只读查询核对关键状态。[夹具组](../../tools/probes/probelib/fixtures.py) · [共享场景模块](../../tools/probes/probelib/scenes.py)
3. **安全落地与稳定确认**：先铺支撑面并清空站位，再调用 `move_player` 核对维度、坐标、朝向、着地与生命；双端场景等待客户端同步、手持物与准星命中后再投递交互。

## 4. 投递动作、批量读取与判定清理

- **一次动作与可追溯性**：有副作用的表达式走 `case.action(side, expression)`，控制台命令走 `case.commands(...)`。AutoJS `logEval` 默认关闭，每次 RPC 的 `actionId` 与精简 `exprPreview` 统一落入 `{side}-rpc-{pid}.jsonl`。
- **脚本模块生命周期**：新增游戏内 JS 逻辑放入独立 `scripts/*.js` 模块，在探针定义的 `modules=(ScriptModule('server'|'client'|'both', 'scripts/xxx.js'),)` 中声明；`Runtime` 在启动、重启与 `Case.reload_resources()` 后按声明顺序自动安装，不写入手工 `install(...)` 调用。大型内嵌 JS 表达式应迁入脚本模块并由 Python 传 JSON 参数。
- **桥接操作边界**：脚本通过 `Probe` 包装函数调用桥接 Java 适配器的公开静态操作；脚本不得直接加载宿主生产类型。`check-probes.py` 会从桥接源码生成操作清单并校验调用方法与参数数量。
- **同页单次批量读回**：读取整页网格、槽位或关联状态时，在 Java 桥接适配器中提供同代批量快照（如 `JournalUiProbe#gridPageBatch`），避免逐格高频 RPC，且直接从活动布局节点读取真实坐标而非镜像生产排版公式。
- **区分无命中与目标缺失**：所有观察型检查明确区分「完成观测无命中」与「目标缺失 / `hasTooltip=false` / 空列表」，发现目标缺失显式失败或记录到缺口区。
- **必验项闭环与清理**：核心用例在所属模块的 `ProbeSpec.required` 声明全部必验 `Check`，并用 `case.check` / `case.await_check` 绑定 `actions=(action_id,)`；修改世界或玩家状态前调用 `case.own_scene()`、`case.own_table(...)` 或 `case.defer(...)`。

## 5. 静态门禁与验证交付

提交前按顺序执行仓库静态检查（`check-all.py` 已内置 `check-probes.py`，自动核对 Python 语法、探针目录与夹具组、`Check` 声明完整性、脚本模块存在性、按实际会话端集合检查重复导出与 `Probe` 引用、桥接公开操作清单与静态调用、宿主类型隔离、孤儿场景 JSON、未挂接 GLM 及自证汇总反模式）：

```powershell
python tools/checks/check-probes.py
python tools/checks/check-all.py
```

未获授权前仅完成静态门禁与离线产物验证；获得当轮授权后对改动产物定向执行实机探针，并用 `python tools/diagnostics/probe_digest.py summary <run_dir>` 与 `triage <run_dir>` 核对改动结果、隐性日志异常、界面帧与覆盖缺口。
