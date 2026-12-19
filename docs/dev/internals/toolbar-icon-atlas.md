# UI 图标与控件皮肤图集

## 1. 工程与取样

| 职责 | 入口 |
|---|---|
| 编辑图标与控件皮肤 | [Aseprite 工程](../../../texture_files/aseprite/ui/ui_atlas.aseprite) |
| 游戏共享贴图 | [`ui_atlas.png`](../../../common/src/main/resources/assets/unsuspiciousblock/textures/gui/ui_atlas.png)，`256 × 160` RGBA |
| 目录条目与居中无字锁 | [目录皮肤工程](../../../texture_files/aseprite/ui/catalog_entry.aseprite) · [游戏贴图](../../../common/src/main/resources/assets/unsuspiciousblock/textures/gui/catalog_entry.png) |
| 空档案发掘插画 | [欢迎页工程](../../../texture_files/aseprite/ui/journal_welcome.aseprite) · [游戏贴图](../../../common/src/main/resources/assets/unsuspiciousblock/textures/gui/journal_welcome.png)，`WelcomeStatsPanel` 按原尺寸绘制 |
| 运行时切片坐标、尺寸和九宫格边距 | [`UiAtlas`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/client/ui/theme/UiAtlas.java) |
| 书本控件状态与按钮皮肤 | [`JournalControls`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/client/ui/theme/JournalControls.java) · [`UnsuspiciousUiTheme`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/client/ui/theme/UnsuspiciousUiTheme.java) |

Aseprite 中每个精灵使用独立图层和同名切片，切片的完整矩形包含取样所需的透明边缘。Java 以矩形左上角和宽高取样。九宫格切片的中心对应 UI Kit 的可拉伸区域，四周的固定边宽对应 `UiNineSlice` 的 `corner`。

## 2. 分区与状态

| 功能区 | 内容 |
|---|---|
| `Shared`、`HUD`、`External Links` | 通用动作、未知物品占位、可染色的猫爪 HUD 和欢迎页外链 |
| `Catalog`、`Log` | 目录搜索、排序、树节点与徽章，日志工具、备注和批量选择 |
| `Pottery Wheel`、`Loot Tracking` | 陶轮模式、灯箱深色字形和追踪状态 |
| `Scenario`、`Tooltip` | 场景参数、条件、计算状态、灯箱操作及暗底高对比字形 |
| `Book` | 翻页的常态、悬停、禁用态，侧签的常态和悬停态，书签的常态、悬停和选中态 |
| `Skins`、`Toast` | 按钮、分类卡、胶囊、插槽、Toast 外框和图标槽的九宫格皮肤 |

`Icon.CHECK` 共用 `ENABLED` 切片，`Icon.FAVORITE_BADGE` 共用 `SORT_FAVORITE` 切片。两个别名保留各自的调用语义。计算状态按未计算、查询中、读取中、计算中、已就绪和失败取样，其中查询中、读取中与计算中分别使用独立循环动画切片序列；翻页方向和侧签由对应方法按状态取样。按钮的共享状态由 `UiSkinImages` 声明。

## 3. 修改流程

1. 在工程中编辑对应图层，保留精灵的切片矩形及九宫格中心。新增精灵时按用途放入相应组，并给图层和切片使用一致的名称。
2. 将整个单帧画布以 1× 导出到 `common/src/main/resources/assets/unsuspiciousblock/textures/gui/ui_atlas.png`。
3. 切片的坐标、宽高、九宫格中心或画布尺寸有变动时，同步 `UiAtlas` 中的取样参数。验收时对照 Aseprite 切片、PNG 和 Java 取样参数，核对控件各态。

场景页、条件分区和合集卡片的底纹由 [`ScenarioAtlas`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/client/ui/theme/ScenarioAtlas.java) 从 [`scenario_panels.png`](../../../common/src/main/resources/assets/unsuspiciousblock/textures/gui/scenario_panels.png) 取样，绘制入口为 [`generate_scenario_atlas.py`](../../../tools/drawer/generate_scenario_atlas.py)。

[客户端与 GUI](../subsystems/client-ui.md) · [笔记 GUI 内部机制](journal-ui-internals.md) · [仓库工具](../../../tools/README.md)
