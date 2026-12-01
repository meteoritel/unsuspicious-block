# 探针使用与诊断指南

本指南说明 NeoForge 探针的授权、运行与场景编写。会话架构、素材入口和选跑矩阵见[探针工具](../../tools/probes/README.md)。

## 1. 授权与工具选择

Agent 调用任何探针前，须遵守仓库根目录 `AGENTS.md` 中的「探针调用授权」：

- 未获用户明确授权时，禁止主动执行探针脚本或启动带探针的游戏进程。
- 已获授权时，仅在用户允许范围内执行，并在完成后准确报告运行范围、截图路径与断言结果。
- 启动前合并可共用同一构建、模组配置和世界的验收场景。一次运行尽量采齐实际玩法、概率证据、UI、日志与需要的性能数据，保留原始输出供离线分析。仅在验收需要隔离环境、相关代码或输入已变更，或已有证据缺少必要观测时另开会话。

| 探针形态 | 存放位置 | 用途与生命周期 |
|---|---|---|
| **核心回归探针** | [`tools/probes/`](../../tools/probes/README.md) | 覆盖主链路记账、同步、持久化与关键视口；随代码长期演进并纳入 Git |
| **战利品数据流探针** | [`tools/probes/loot_injection/`](../../tools/probes/loot_injection/README.md) | 从主入口运行 GLM、真实抽取、宿主场景和考古笔记概率验证，按需采集 Spark |
| **命令日志 / Wiki 素材** | [`tools/probes/`](../../tools/probes/README.md#命令日志与素材) | 数据包函数与真实玩家验证、工作台和范围扫描截图、JEI 配方卡片 |
| **可复用专项巡检模板** | [`tools/probes/inspect_tooltips.py`](../../tools/probes/inspect_tooltips.py) | 纯检查全部物品 Tooltip 双语文案、色值、像素行宽与真实容器悬停 PNG |
| **性能基准** | [`tools/probes/benchmark.py`](../../tools/probes/benchmark.py) | 单独采集真实负载并比较同口径原始记录 |
| **临时诊断 / 截图探针** | `.local/probes/scripts/` | 定向复现 UI 缺陷、切换语言截多图、排查崩溃 |

## 2. 环境准备与快速校验

首次在本机运行探针前完成以下步骤：

1. **构建宿主 JAR 与 Manifest**：从远程 Maven 解析固定的 UI Kit 版本，运行 `./gradlew.bat build writeProbeArtifact --no-daemon` 生成 `build/probes/artifact.json`。
2. **本地探针配置**。复制 [`config.example.json`](../../tools/probes/config.example.json) 为 `.local/probes.json`，接受 Minecraft EULA 后设置 `"acceptEula": true`。所选用例需要 AutoJS 时，填写本机 `autojsJar` 与 `rhinoJar` 的绝对路径。
3. **后台客户端**：Windows 在本地配置设置 `"background": true`，或命令行传入 `--background`。客户端在独立 desktop 内渲染，主桌面与系统鼠标保持原有归属；运行结果见 `manifest.json` 的 `desktop` 字段。
4. **检查端口与配置**。游戏服务端使用 `gamePort`，默认 25575。声明 AutoJS 的端独占对应 MCP 端口，服务端默认 25585，客户端默认 25586。选定端口须互异且空闲。

快速干跑验证配置与产物配对（不启动游戏进程）：

```powershell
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

# 使用同一发布物运行自动功能回归与配方导出
python tools/probes/run.py --background --artifact build/probes/artifact.json --suite all
```

判定与输出约定：

- 退出码：`0` 为选定用例全通过，`1` 为业务断言失败，`2` 为配置、MCP 协议、截图采集或环境错误。
- 判定源为 `probe-run.json`。每个会话目录保存 `manifest.json`、运行日志与 PNG，HTML 和 JUnit 由原始记录派生。
- 定向选跑映射表与核心用例职责见[核心探针](../../tools/probes/README.md)。

运行时显式选择套件或用例。修改判定前先写下业务预期、观察来源及应失败的反例。性能采样与对照的命令、范围和接入见[性能基准](../../tools/probes/README.md#性能基准)。

### 选择场景和观察方式

优先把固定世界搭建写入 `tools/probes/datapack/data/usb_probe/function/`，在用例中声明所需函数和夹具。世界方块、实体和命令返回可以经 stdin 执行命令后读取本轮日志。运行存储只写实际观察，业务期望留在 `Verdict` 中。`cat-bond-command` 展示真实玩家接入、运行标识和日志读回。

需要读取应用状态、真实客户端输入或验证双端同步时，在相应端接入 AutoJS。发布用素材通过 `--suite assets` 或明确的用例 ID 获取，`wiki-reader-screenshot` 需要可见客户端按 F2。 [命令日志与素材](../../tools/probes/README.md#命令日志与素材)

## 4. 编写临时诊断与 GUI 截图探针

需要临时排查 UI 输入或复现特定战利品表崩溃时，在 `.local/probes/scripts/` 编写 Python 脚本，复用 [`Runtime`](../../tools/probes/probelib/runtime.py)、[`Case`](../../tools/probes/probelib/cases.py) 和[运行目录解析](../../tools/probes/probelib/workspace.py)。

### 4.1 最小脚本骨架

```python
import sys
from pathlib import Path

ROOT = Path(r'<仓库根目录>')
sys.path.insert(0, str(ROOT / 'tools/probes'))

from probelib.cases import Case, wait_for
from probelib.runtime import LaunchNeeds, Runtime, WITH_CLIENT, read_config
from probelib.workspace import resolve_run_directory

needs = LaunchNeeds(WITH_CLIENT)
config = read_config(ROOT / '.local/probes.json', needs.script_sides)
run_dir = resolve_run_directory(ROOT, prefix='inspect-')
run_dir.mkdir(parents=True)

runtime = Runtime(ROOT, run_dir, config, needs)
record = dict(name='inspect', phase='prepare', actions=[], assertions=[], screenshots=[])
case = None

try:
    runtime.prepare(ROOT / 'build/probes/artifact.json')
    runtime.start('server')
    case = Case(runtime, record)

    # 如需切换语言，应在启动客户端前写入 client/options.txt（见 4.2）
    options_file = runtime.directory / 'client/options.txt'
    options_file.parent.mkdir(parents=True, exist_ok=True)
    options_file.write_text('lang:zh_cn\n', encoding='utf-8')

    # 通过 case.client 首次启动并等待双端玩家就绪
    client = case.client
    case.action('server', 'Probe.command("execute as UsbProbe run usb give journal")')
    ...
finally:
    record['cleanupErrors'] = case.cleanup() if case is not None else []
    record['cleanupErrors'].extend(runtime.close())
```

### 4.2 多语言与资源包切换

- 在调用 `runtime.start('client')`（或首次访问 `case.client`）**之前**写入 `<run_dir>/client/options.txt` 的 `lang:zh_cn` 或 `lang:en_us`。
- 在游戏已启动后调用 `mc.reloadResourcePacks().join()` 会阻塞主线程超过 AutoJS `3000ms` 同步求值上限，导致 `eval_js` 超时断开；多语种截屏应分两次独立 `Runtime`（各自全新目录）预先写入 `options.txt`。

### 4.3 GUI 操作、悬停与截图时序

1. **打开笔记与点击控件**：使用 `Probe.openJournal()` 或执行 `/execute as UsbProbe run ...` 后 `case.stable_layout()`，再用 `case.click('<layout-key>')` 点击目标；每次交互前后重新读取 `Probe.layout()` 获取最新坐标与可见裁剪区。无业务 key 的字段可通过唯一语义选择器定位，例如 `case.click({'kind': 'TEXT_INPUT', 'name': '<字段名>'})`；字段值与逻辑焦点也来自同一活动快照。
2. **模拟滚轮与按键**：使用 `Probe.scroll(selector, delta)` 与 `Probe.key(keyCode, modifiers)`，由 UI 输入 module 统一派发。发送滚轮后若界面启用平滑滚动插值，使用 `wait_for(...)` 等待预期位置后再截图。
3. **悬停 Tooltip 截图**：使用 `case.hover('<layout-key>')` 由已安装的 GLFW 回调更新 `MouseHandler`，系统鼠标保持原位，再调用 `case.screenshot('<tag>')`；`Case.screenshot` 会清除无关 Toast、等待布局连续两帧稳定并验证输出 PNG 尺寸。

业务完成条件使用 `case.expect(label, query, accept, expected=...)`，query 仅读取真实状态；超时形成带最后 actual 的业务失败。启动、布局和采集前置使用 `wait_for(...)`。实际输入只投递一次，等待期间持续查询；传输和程序异常交给运行器记录并停止实例。

准备场景时用 `case.own_scene()` 登记自有区域和权限恢复，用 `case.own_table(table)` 经正式命令建立单表基线；额外资源创建后立即 `case.defer(side, expression)` 登记清理。清理表达式通过当前 Runtime 连接执行，避免捕获重启前的 control。破坏性表单使用专属表，实物预期采用固定输入与玩法常量；镜像检查读取自然网络同步后的状态。

### 4.4 Rhino / AutoJS 短求值注意事项

| 场景 | 正确写法 | 说明 |
|---|---|---|
| **求值耗时限制** | 保持单次 `eval_js` 为纯同步短操作 | AutoJS `eval_js` 有约 3 秒同步超时；耗时过程用 Python `wait_for(...)` 分步轮询 |
| **需要玩家源的指令** | `case.action('server', 'Probe.command("execute as UsbProbe run ...")')` | `Probe.command(...)` 以控制台身份执行，依赖玩家上下文的指令使用 `execute as` |
| **Long 观察值** | 使用共享观察的十进制字符串，需要计算时 Python `int(value)` | 保留 Java 64 位整数精度，避免先转换成 JavaScript Number |
| **Java 反射与类型判断** | 直接使用 `Probe.type('...')` 与 `instanceof` | Rhino 代理对象调用 JS `.getClass()` 易触发歧义；优先通过 [`shared.js`](../../tools/probes/scripts/shared.js) 与 [`client.js`](../../tools/probes/scripts/client.js) 封装的助手访问类 |
| **Windows 运行目录锁定** | 每次测试创建全新目录，避免覆盖旧 `run_dir` | Windows 上日志句柄未完全释放前复用旧目录容易触发文件占用或残留 `world/` 状态干扰 |

## 5. 常见故障排查

| 现象 | 排查重点 |
|---|---|
| `Port ... already in use` | 检查是否有上一次异常退出的 `java.exe` 残留占用 `25575 / 25585 / 25586`，清理后再启动 |
| `宿主发布 JAR 未内嵌 kit` 或版本不一致 | 重新执行 `./gradlew.bat build writeProbeArtifact --no-daemon` 更新 `build/probes/artifact.json` |
| `eval_js` 超时断开 | 核对脚本是否在单次 `eval_js` 内执行了 `.join()`、重型资源重载或死循环 |
| 客户端启动即退出 | 检查运行目录下的客户端进程日志、`acceptEula` 配置，以及桌面/OpenGL 会话是否可用 |

## 6. 相关文档

- [核心探针（套件结构与用例矩阵）](../../tools/probes/README.md)
- [开发流程](development.md)
- [仓库工具](../../tools/README.md)
- [UI Kit 宿主接入](../dev/internals/ui-kit-api.md)
