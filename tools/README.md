# 仓库工具

`tools/` 统一收纳源码与发布校验、纹理生成、运行诊断及 NeoForge 探针。命令入口基于 Python 3.12+ 与 Git，默认从自身位置向上定位仓库根目录，中文诊断输出统一使用 UTF-8。`drawer/` 额外依赖 Pillow，探针按用例装入 AutoJS、Java 桥接与 JEI。

## 目录分包与依赖架构

| 子包 | 职责 | 关键约束 |
|---|---|---|
| [`toolslib/`](toolslib/) | 跨工具公共底座 | 深度无关的 `repo_root()`、Git 可分发文件清单、`mod_assets_dir()` 与控制台编码初始化 |
| [`checks/`](checks/) | 源码、文档、i18n、隔离、UI Kit 与发布物校验 | 独占 [`checkslib/`](checks/checkslib/) 解析源码与配置，不修改被检文件 |
| [`drawer/`](drawer/) | 程序化像素艺术与 UI 纹理生成框架及脚本 | 基于 [`drawlib/`](drawer/drawlib/) 封装画布、色板、ASCII 字形、九宫格、防重叠图集与预览 |
| [`diagnostics/`](diagnostics/) | 运行日志分析、存档检验和探针离线复核 | 源存档只读；探针复核写回与 HTML 重绘限定在指定运行目录 |
| [`probes/`](probes/README.md) | NeoForge 功能探针、素材采集、专项巡检与性能基准 | 按用例准备隔离会话，采集游戏日志、客户端截图和 JEI 卡片 |

```mermaid
flowchart LR
    CK["checks/ (源码与构建门禁)"] --> CL["checks/checkslib/"]
    DR["drawer/ (贴图生成与 --check)"] --> DL["drawer/drawlib/"]
    DG["diagnostics/ (日志与存档诊断)"] --> TL["toolslib/ (仓库定位与 CLI)"]
    DG --> EV["probelib (证据读取、复核与报告)"]
    PR["probes/run.py (本地开发探针)"] --> EV
    PR --> TL
    PR --> Bridge["probes/bridge/ (AutoJS 与 JEI 桥接)"]
    CL --> TL
    DL --> TL
```

所有子包入口均支持直接通过 `python tools/<子包>/<脚本>.py` 从任意工作目录执行，无需额外设置 `PYTHONPATH`。

## 校验入口 (`checks/`)

| 用途 | 命令 |
|---|---|
| 固定顺序执行源码检查 | `python tools/checks/check-all.py` |
| 局部执行，仍保持固定顺序 | `python tools/checks/check-all.py --only docs --only i18n` |
| 平台与端隔离 | `python tools/checks/check-isolation.py` |
| UI Kit 消费边界 | `python tools/checks/check-ui-kit-boundaries.py` |
| 文档链接、图片和导航 | `python tools/checks/check-docs.py` |
| 同时核对本地根规则的出站链接 | `python tools/checks/check-docs.py --include-local-rules` |
| 中英语言文件配对、JSON、值与 key | `python tools/checks/check-i18n.py` |
| JSON 与 Mixin/SPI/平台资源接线 | `python tools/checks/check-wiring.py` |
| 探针契约、场景闭环、必验项与反模式门禁 | `python tools/checks/check-probes.py` |

每个入口支持 `--root <项目目录>`；具体参数查 `--help`。通过返回 `0`，发现违规返回 `1`，缺少必需输入或工具环境错误返回 `2`。诊断包含文件、可确定的行号、规则 ID 和问题。

已授权的 AutoJS 会话在准备阶段执行探针契约门禁。脚本与桥接声明见[探针编写指南](../docs/guides/probe-authoring.md)。

文档检查解析文件目标和 Wiki 无扩展名页名，隔离代码围栏与行内代码，核对文档入口可达性。标题锚点由编辑核对，新增交叉引用使用文件链接与小节名称。写作语义按[文档维护](../docs/README.md)审校。

语言检查覆盖源码资源中的 `en_us.json` 与 `zh_cn.json`；格式合法、顶层对象、翻译字符串和 key 集合分别核对。接线检查读取源码配置，生成的 refmap 和元数据展开结果由构建处理；外部类型由编译依赖解析。

### 依赖与边界检查规则

Java 引用扫描会跳过注释、字符串、字符字面量与 Text Block，解析显式导入、静态导入、全限定引用以及源码可判定的同包和通配导入类型。Loader API 与平台实现类型留在平台源集，客户端类型由客户端所有者消费。

客户端所有者统一按模组根包下的 `client` 包及其子包识别（规则见 [`boundaries.py`](checks/checkslib/boundaries.py)）。`core`、公共 `platform` 与公共 Loader 入口仅使用共享契约；原版 Minecraft、Loader 客户端 API、渲染类型与 UI Kit 仅由客户端所有者消费。`ModPayloads` 中的 S2C 条目仅声明类型与 Codec，客户端接收函数由 `ClientPayloadBindings` 持有。

隔离检查同时核对 `common` 下的 `core / client / platform` 归属、Loader 下的 `client / platform` 归属、根包保留入口以及 `package` 与源码目录路径的一致性。接线检查要求 Mixin 的 `package` 限定在专属注入包，且客户端 Mixin 登记在 `client` 数组；SPI、元数据与反射加载的运行时语义结合对应入口及实机验收核对。

UI Kit 检查覆盖公开包消费、客户端归属、已退出仓内的旧 kit 目录/包以及遗留原生控件。静态引用与可定位结构由脚本判定；环境守卫、反射、回调与游戏效果结合源码及实机验收核对。

### 构建与产物打包检查

`./gradlew.bat build` 执行源码校验和双端 UI Kit 打包校验。`:fabric:check` 与 `:neoforge:check` 各自校验本平台的发布 JAR，根任务 `:checkUiKitPackaging` 汇总两端校验。归档直接取 Fabric `remapJar` 和 NeoForge `jar` 的输出，后者包含 `jarJar` 生成的内嵌内容。

`tools/checks/check-ui-kit-packaging.py` 接收 `--fabric-jar` 或 `--neoforge-jar` 指定的归档路径，也可同时传入两端。它核对内嵌平台库、精确版本约束、宿主误展开的库类与旧 kit。必需输入缺失返回 `2`，归档或元数据违规返回 `1`。

Gradle 默认使用 `python`，可通过 `-Prepository_python=<解释器路径>` 指定。宿主通过远程 Maven 解析精确的 UI Kit 版本，构建 Release 使用同一来源。PR / 分支 CI 直接运行源码检查。[依赖环境](../docs/dev/foundation/architecture.md)

## 纹理绘制架构 (`drawer/`)

[`drawlib/`](drawer/drawlib/) 为仓内程序化像素艺术提供统一抽象：采用 `(x, y, width, height)` 宽高安全原语替代原始 PIL 闭区间矩形，统一十六进制/RGBA 解析与继承色板（`Palette`）、带尺寸/色标校验及 X 轴镜像的 ASCII 像素字符矩阵渲染、即时越界与防重叠校验的 `AtlasBuilder` 局部坐标托管、棋盘格放大预览，以及支持 `--root`、`--output`、`--preview` 与 `--check`（逐像素一致性比对）的 `TextureSpec` 运行器。

| 入口 | 用途 | 产物目标 |
|---|---|---|
| [`generate_all.py`](drawer/generate_all.py) | 批量生成、预览或用 `--check` 校验程序化贴图 | 批量入口已注册的贴图 |
| [`generate_scenario_atlas.py`](drawer/generate_scenario_atlas.py) | 生成场景页、条件分区、详情卡片与合集卡片专用 9-slice 底板图集 | `textures/gui/scenario_panels.png` (`128x16`) |
| [`generate_book_texture.py`](drawer/generate_book_texture.py) | 生成考古笔记双页书本背景 | `textures/gui/archaeology_journal_book.png` (`384x256`) |
| [`generate_log_entry_texture.py`](drawer/generate_log_entry_texture.py) | 生成考古日志条目三态圆角底纹 | `textures/gui/log_entry.png` (`148x78`) |
| [`generate_lantern_pet_texture.py`](drawer/generate_lantern_pet_texture.py) | 生成灵魂提灯宠物实体贴图 | `textures/entity/soul_lantern_pet.png` (`64x64`) |

修改程序化纹理时先更新对应生成器，再运行 `python tools/drawer/generate_all.py` 导出 PNG。使用 `python tools/drawer/generate_all.py --check` 校验程序化贴图。UI 图标与控件皮肤图集由 Aseprite 工程导出，编辑和取样流程见 [UI 图标与控件皮肤图集](../docs/dev/internals/toolbar-icon-atlas.md)。

## 运行与存档诊断 (`diagnostics/`)

| 入口 | 用途 | 参数查 `--help` |
|---|---|---|
| [`probe_digest.py`](diagnostics/probe_digest.py) | 按运行目录复核机器结果、证据完整性与分项判断，见[离线复核与写回](../docs/guides/probes.md#4-离线复核与写回) | `summary` 摘要、`triage` 快筛、`slice` 按步骤或原文位置切片、`review` 导出复核表或用 `--input` 写回、`refresh` 仅重绘 HTML |
| [`loot_simulation_profile.py`](diagnostics/loot_simulation_profile.py) | 关联目录重建或启动会话日志，导出逐表计时、测量与黑箱试抽磁盘命中、惰性预热、场景投递、四层编码与客户端阶段耗时 | 支持 `--log`、`--client-log`、`--round`（含 `session`）、`--baseline`、`--csv`、`--report`、`--evidence` |
| [`read_loot_probability_save.py`](diagnostics/read_loot_probability_save.py) | 扫描 `<world>/data/unsuspiciousblock/loot_cache/` 的测量与黑箱试抽分区，输出格式版本、桶分布与按表汇总 | 支持显式缓存目录、`--table` 展开条目、`--show-items` 展开逐签名与来源概率 |

## 相关文档

- [开发流程](../docs/guides/development.md)
- 新增或修改探针见[探针编写指南](../docs/guides/probe-authoring.md)。
- 运行探针见[探针使用指南](../docs/guides/probes.md)。
- [核心探针](probes/README.md)
- [UI Kit 宿主接入](../docs/dev/internals/ui-kit-api.md)
- [UI 图标与控件皮肤图集](../docs/dev/internals/toolbar-icon-atlas.md)
