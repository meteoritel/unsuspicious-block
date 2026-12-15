# 探针编写指南

新增或修改 NeoForge 探针时，按以下顺序实现。执行权限由仓库根目录 `AGENTS.md` 的「探针调用授权」规定。实机输入、证据留存和串行收敛见[实机验收步骤](probes.md#实机验收步骤)。

## 1. 确定入口和判定依据

写下要验证的业务行为、触发它的正式入口、独立预期、观察来源，以及一个应使断言失败的反例。需要验证开箱、使用道具、网络同步或 UI 时，分别走实际宿主、玩家输入、网络回包或活动界面。固定夹具提供输入和前置条件。预期来自玩法契约、夹具本身可独立推导的结果，或另一路径获取的真实游戏观察。保留原始结果与独立预期供比较。[扫描取物用例](../../tools/probes/probelib/journal_cases.py) · [真实开奖对照](../../tools/probes/loot_injection/frequency.py)

按观察面选择模块。`Runtime` 持有会话和进程，`Case` 编排单个用例的动作、判定和清理。共享模块隐藏传输、布局和截图实现。同一场景的固定布景放入数据包，动态业务对象与读回留在用例脚本。用删除判断评估模块深度。若移除模块后共用的就绪或资源管理步骤会在多个用例重现，该模块提供了复用价值。新增 seam 前确认存在实际需要切换的 adapter。[会话实现](../../tools/probes/probelib/runtime.py) · [用例接口](../../tools/probes/probelib/cases.py)

| 观察面 | 接入点 |
| --- | --- |
| 命令回执、方块和实体条件 | 用 `ServerConsole` 向专用服务端投递命令并读日志。仅用控制台的用例声明 `autojs=()`。[命令用例](../../tools/probes/probelib/command_cases.py) |
| 游戏对象、玩家交互、双端同步或 UI | 用 AutoJS 在实际拥有状态的一端取值。双端用例通过 `case.client` 启动或获取客户端，并用 `case.server` 获取服务端接口。[双端用例](../../tools/probes/probelib/journal_cases.py) |
| GLM、第三方模组、真实世界与概率对照 | 在战利品专项入口增加数据和观察，复用其现有会话与开奖流程。[战利品探针](../../tools/probes/loot_injection/README.md) |

**完成条件**　能指出从输入经过正式入口到观察结果的链路，且所写反例会改变必验项的 `actual`。

## 2. 先搭建稳定场景

1. **固定目标。** 简单场景用固定维度、地面高度和坐标。依赖自然结构或群系时，用隔离世界副本或固定种子，由服务端定位并读取实际结构或群系。玩家在安全落点等待定位和布景。将维度、坐标、种子和必要的环境条件写入观察记录。[结构定位与观测](../../tools/probes/loot_injection/run.py)
2. **加载后施工。** 将方块、实体和固定世界配置写入 `.mcfunction`。核心探针的函数及依赖资源放在 `tools/probes/datapack/`，在 `LaunchNeeds.fixtures` 声明所用路径。AutoJS 主世界场景通过 `load_area(case, x1, z1, x2, z2)` 等待整个布景区域的区块加载。然后用 `build_scene(case, "function ...")` 执行命令，再用 `require_blocks` 或专用只读查询核对关键状态。命令队列回执只确认已处理到指定阶段。其他维度和纯控制台场景按实际维度加载并读回。[共享场景模块](../../tools/probes/probelib/scenes.py) · [夹具装配](../../tools/probes/probelib/runtime.py)
3. **安全落地。** 先铺实体支撑面，清空站位及头顶空间，隔开坠落、窒息、怪物、火焰和击退风险，再将玩家传送到已准备的落点和朝向。长距离场景优先用固定种子或隔离世界把目标放到安全落点附近，避免让玩家搜索或反复远程移动。必须在远处加载目标时，先让玩家留在已加载的安全区并使用旁观或创造模式，场景就绪后再移动一次。需要走动的场景先铺好整条路径。场景稳定后确认位置和生命，再切换到业务所需的模式。业务与游戏模式无关时可用创造模式保护测试玩家，涉及生存结算、伤害或消耗时保留所需模式并控制环境。[落点与位置读回](../../tools/probes/loot_injection/frequency.py)
4. **确认稳定。** 主世界落地场景用 `move_player(case, position, rotation)`，它先核对支撑和空间，再移动玩家。服务端跨 tick 核对维度、位置、朝向、着地与生命值。双端用例等待客户端同步后，再按用例读回手持物、实际准星命中及可用输入界面。观察记录保存传送前后的玩家状态和最后一次读回。[共享场景模块](../../tools/probes/probelib/scenes.py) · [真实输入前置](../../tools/probes/probelib/journal_cases.py)

固定坐标的最小布景示例。加载目标区块后由控制台在指定维度调用函数，然后从函数外确认落点和目标方块，再传送已接入的测试玩家。

```mcfunction
fill 7 99 7 10 99 10 minecraft:stone
fill 7 100 7 10 102 10 minecraft:air
setblock 8 100 10 minecraft:chest
```

在此场景中使用 `execute in minecraft:overworld run tp UsbProbe 8.5 100 8.5 0 30` 落到石面上。需要以玩家为命令源并按其位置解析相对坐标时，用 `execute as UsbProbe at @s run function <命名空间>:<路径>`。`as` 设置执行者，`at @s` 同步执行位置、维度和朝向。使用手动接入玩家的控制台用例从连接日志取身份。[真实玩家命令用例](../../tools/probes/probelib/command_cases.py)

**完成条件**　业务动作前能独立读回场景状态、稳定站位和未受布景影响的生命状态。失败时，记录能区分区块未就绪、布景错误、玩家未稳定和客户端未同步。

## 3. 投递动作并读取结果

- **控制台。** `ServerConsole.command(...)` 写入 stdin，`wait(...)` 从当前进程日志按偏移读取完整行。需要证明命令成功时，用 `execute store success` 和 `execute store result` 或直接读回受影响状态。日志证据绑定本轮运行标识与场景阶段。[日志接口](../../tools/probes/probelib/console.py) · [命令返回示例](../../tools/probes/datapack/data/usb_probe/function/cat_bond_command.mcfunction)
- **AutoJS。** Python 通过 `Probe.*` 编排动作和读回，JS 负责指定执行端、投递动作和解码结果。`Probe.command(...)` 以控制台身份执行，抑制游戏输出，其 `true` 只表示调用返回。[命令与游戏入口](../../tools/probes/scripts/server.js) · [共享观察](../../tools/probes/scripts/shared.js)
- **Java 桥接。** 宿主状态的观察和夹具操作写入 `tools/probes/bridge/` 下对应领域的静态适配器。每个入口提供完整的观察结果或执行一个明确的夹具动作，在 Javadoc 说明执行端、就绪条件和缺失值。使用宿主当前状态和活动 Screen 采集证据。Java 按报告需要投影 JSON，跨端传递的 Java `long` 用十进制字符串表示。会话使用所选宿主发布 JAR 编译桥接，仅在启用 AutoJS 的端装入，并将双方的 SHA-256 记入会话清单。[桥接工程](../../tools/probes/bridge/build.gradle) · [会话装配](../../tools/probes/probelib/runtime.py)
- **脚本契约。** 将类名字面量传给 `Probe.type`，在 JS 和 Python 调用点用 `@java` 声明适配器成员。数据包重载期间需要轮询时，用 `Java.loadClass` 直接访问适配器，待状态就绪后恢复脚本作用域。目录编译与投影、性能基准和区块加载专项直接观察生产类型时，按脚本路径、类名和用途登记例外。脚本契约检查报告新增直连的调用行，并提示清理已失效的登记。[静态门禁](../../tools/checks/checkslib/probe_contracts.py) · [重载代次查询](../../tools/probes/probelib/cases.py)
- **一次动作。** 有副作用的表达式走 `case.action(side, expression)`。每次动作写入统一记录，包含 `channel`（如 `autojs.action`/`console`）、`status`（`pending`/`submitted`/`completed`/`error`）、`submittedAt`/`completedAt` 与失败分类。`eval_js` 超时后游戏线程仍可能完成动作，现有接口按动作 ID 回查，结果不明则结束实例。轮询使用只读条件。重载、重建、发包和截图等先提交一次，再用 Python 等待新的代次、回包或帧回执。单次 AutoJS 同步求值上限为 3 秒，批量观察按这个上限拆分。[动作回查](../../tools/probes/probelib/autojs.py) · [重载观测](../../tools/probes/loot_injection/frequency.py)
- **实际界面。** 用 `case.click(...)` 或 `case.hover(...)` 按稳定业务 key 或唯一语义选择器操作活动布局。等待输入目标可见并命中，操作后核对实际页面、字段或服务端结果。验证 Tab、滚轮或右键时投递对应输入。通过 `case.screenshot(...)` 采集完成帧，同页能显示的关键状态合并到一张图，结构化断言记录各值。[界面用例](../../tools/probes/probelib/ui_cases.py) · [截图接口](../../tools/probes/probelib/screenshots.py)

**完成条件**　每个动作的执行端、入口和提交次数可追踪。每个异步结果有独立读回条件，超时可区分动作结果不明和业务状态未达到预期。

## 4. 登记判定和清理

- **登记。** 核心用例在 `selection.py` 通过 `ProbeSpec` 声明启动端、AutoJS 需求、夹具和 `Check`。需要保留独立世界、修改全局世界状态或验证重启时使用 `own_world=True`。声明为 `gui` 的用例需要实际 PNG，失败诊断图只用于定位问题。[用例登记](../../tools/probes/probelib/selection.py) · [判定入口](../../tools/probes/run.py)
- **判定。** 使用 `case.check` 或 `case.await_check` 完成必验项。动作提交后立即保存 `case.last_action`，通过 `actions=(action_id,)` 关联到使用该动作结果的检查。纯观察用例直接记录观察。若比较值取自更大的原始结果，可用 `observation=` 保留该结果。用 `case.expect` 等待业务结果，用 `wait_for` 等待启动或场景前置。专项结果统一归入 `pass`/`fail`/`error`/`skipped`/`not_covered`，由 `probelib/execution.py` 决定退出码并派生报告。[断言模块](../../tools/probes/probelib/verdicts.py) · [统一结果](../../tools/probes/probelib/execution.py)
- **清理。** 在布景或修改玩家前调用 `case.own_scene()`，登记维度、位置、朝向、模式、生命和 op 权限的恢复。`case.own_table(...)` 接管专属表，`load_area` 释放本用例新增的强制加载票据。场景自有实体和其他资源在取得时用 `case.defer(...)` 登记清理。专项在 `finally` 中先清理用例，再调用 `Runtime.close()`。[场景所有权](../../tools/probes/probelib/cases.py) · [共享场景模块](../../tools/probes/probelib/scenes.py)

**完成条件**　每个必验项有判定和原始观察，每项共享状态改动有归属及恢复动作。专属会话持有自己的世界和运行目录。

## 5. 核对证据

先静态核对函数及资源装配、执行者与维度、动作就绪条件和独立预期。取得运行授权后，只对修改完成的产物定向执行，按授权使用同一会话内的受控反例核对用例能发现错误。运行条件和证据路径沿用[开发流程](development.md)与[探针使用指南](probes.md#运行目录与证据)。

**完成条件**　已运行的用例可从报告定位实际值、预期、日志和必要截图，且清理结果可见。仅完成静态核对时，在交付中注明运行验证状态。
