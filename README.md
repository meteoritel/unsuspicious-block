# Unsuspicious Block

[![Minecraft 1.21.1](https://img.shields.io/badge/Minecraft-1.21.1-62B47A?style=flat-square)](https://www.minecraft.net/)
[![Loaders](https://img.shields.io/badge/Loaders-Fabric%20%7C%20NeoForge-3B82F6?style=flat-square)](#运行环境与依赖)
[![Version 1.6.0](https://img.shields.io/badge/Baseline-1.6.0-F59E0B?style=flat-square)](CHANGELOG.md)
[![Java 21](https://img.shields.io/badge/Java-21-ED8B00?style=flat-square)](#运行环境与依赖)
[![Code License: MIT](https://img.shields.io/badge/Code-MIT-0EA5E9?style=flat-square)](LICENSE.txt)
[![Textures: CC BY 4.0](https://img.shields.io/badge/Textures-CC%20BY%204.0-8B5CF6?style=flat-square)](common/src/main/resources/assets/unsuspiciousblock/textures/LICENSE-CC-BY-4.0.txt)

**简体中文** · [English](README_EN.md) · [玩家 Wiki](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Home) · [CurseForge](https://www.curseforge.com/minecraft/mc-mods/unsuspicious-block) · [Modrinth](https://modrinth.com/mod/unsuspicious-block)

**Unsuspicious Block** 是一款面向 Minecraft `1.21.1`（Fabric / NeoForge）的考古探索与发现记录模组。模组围绕“先扫描、再发掘、可查阅”的考古体验，提供可疑方块透视扫描与快速发掘工具、可模拟掉落概率并记录坐标的考古笔记，同时扩展了水域与下界淘洗、制陶、远古植物及遗迹重生成等玩法。

![Unsuspicious Block 玩法概览：使用可疑解析仪范围扫描可疑方块并展示 HUD 汇总与目标详情](docs/image/readme/overview.png)

## 核心玩法

### 探索与发现记录

- **[考古笔记](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Archaeology-Journal)**：按分类收录战利品表及其父子表层级，支持组合环境条件、附魔与幸运值进行掉落概率模拟，并自动记录发掘坐标与历史日志。
- **[可疑解析仪与考古铲](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Reader-and-Shovel)**：单体或范围扫描并透视高亮可疑方块与未开容器，在 HUD 查看汇总与目标详情，配合考古铲一键取出已扫描战利品或连挖清沙。
- **[猫之瞳](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Eye-of-Cat)**：随身携带或装备于护符槽后，在附魔台、铁砧与砂轮中展示完整候选附魔、花费分解与返还预览。
- **[标本箱](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Specimen-Box)**：五格便携收纳容器，放入其中的随身功能物品、兼容饰品与不死图腾在背包内即可持续生效。

### 收集、制作与世界玩法

- **[失落书页与附魔](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Lost-Pages-and-Enchantments)**：将考古发掘的失落书页锻造为附魔书，获得面向打捞、剪毛、刷拭与化石采集的四类专用附魔。
- **[钓鱼打捞与淘盘淘洗](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Fishing-and-Panning)**：在开阔水域打捞按群系分池的沉船物资，或使用铜、金、黑曜石淘盘在水域「闪烁的光」与下界岩浆「幽微的光」中淘洗矿砂与遗物。
- **[纹饰陶轮台](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Pottery-Wheel)**：以黏土与水瓶复制纹饰陶片、定制四面纹饰陶罐，附带 3D 预览灯箱并支持漏斗自动化。
- **[不可疑方块](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Unsuspicious-Blocks)**：将任意物品封存进外观与可疑方块一致的沙子或沙砾中，用于藏宝或地图制作。
- **[咕噜荆芥](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Purrmint)**：通过嗅探兽发掘或河流淘洗获得的远古植物，成熟植株与盆栽可穿墙驱避苦力怕与幻翼并阻止区域内幻翼自然生成。
- **[花火粉与回溯粉](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Spark-and-Rewind-Dust)**：将火把花制为熔炉燃料花火粉，或合成回溯粉在原址重新生成自然遗迹结构（重置宝箱、陷阱与刷怪笼，会覆盖结构内玩家改建）。

## 运行环境与依赖

| 项目 | 要求 |
|---|---|
| Minecraft | `1.21.1` |
| 基准版本 | `1.6.0` |
| 加载器 | Fabric Loader `0.17.0+` / NeoForge `21.1.221+` |
| Java | `21` |
| 多人游戏 | 客户端与服务端均需安装相同版本 |

- **Fabric**：需额外安装 [Fabric API](https://modrinth.com/mod/fabric-api)。
- **NeoForge**：无额外必需依赖。
- **界面依赖库**：模组使用 [Meteo's UI Kit](https://github.com/meteoritel/meteo-s-ui-kit)（`0.1.0-rc1`），发行版 JAR 已内嵌该库，玩家无需单独下载安装。

## 可选模组联动

| 类别 | 支持模组 | 联动效果 |
|---|---|---|
| 配方查询 | **JEI** / **REI** / **EMI** | 展示合成与烧制配方；JEI 额外提供纹饰陶轮台配方分类，并支持在背包、JEI 与考古笔记间按键双向检索（`U` / `R` / `C`） |
| 信息提示 | **Jade** | 查看已扫描可疑方块内容、不可疑方块封存信息及淘洗点类型、剩余次数与倒计时 |
| 饰品与收集 | **Trinkets**（Fabric）/ **Curios**（NeoForge） | 为考古笔记、标本箱提供饰品槽，为猫之瞳提供护符（Charm）槽 |
| 饰品扩展 | **Artifacts** / **Relics** | 兼容的 Artifacts 饰品放入随身标本箱依然生效；开阔水域泥底打捞有 2% 概率额外带出 Relics 饰品 |
| 制陶烧制（仅 NeoForge） | **Mekanism**（`10.7.19+`）/ **Create**（`6.0.10`） | 电力熔炼炉与鼓风机可烧制未烧制纹饰陶片与陶罐并保留纹饰（Create 支持批量烧制） |
| 多人容器（仅 NeoForge） | **Lootr** | 独立归属每名玩家的战利品记录，并将考古铲提取严格绑定到扫描时的容器库存 |

详细联动规则、默认按键与配置文件位置见 Wiki 的[联动与设置](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Compatibility-and-Settings)。

## 文档与开发

- **玩家指南**：[玩家 Wiki](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Home)（安装、快速上手、各系统玩法与常见问题；仓库内源文件见 [docs/wiki/zh-Home.md](docs/wiki/zh-Home.md)）
- **数据包扩展**：[考古笔记目录分类格式](docs/api/journal-categories.md)（面向数据包与整合包作者）
- **开发者文档**：[开发导航](docs/dev/README.md)（`common` / `fabric` / `neoforge` 同源架构、子系统设计、SPI 抽象与开发流程）
- **版本记录**：[更新日志](CHANGELOG.md)（各版本新增内容、变更与修复）

### 从源码构建

需要安装 **JDK 21**。在仓库根目录执行 Gradle 构建命令即可编译全部模块：

```bash
./gradlew build
```

Windows PowerShell 下执行 `.\gradlew.bat build`。界面库依赖通过项目远程 Maven 自动解析，多平台构建细节与开发环境说明见[架构总览](docs/dev/foundation/architecture.md)与[开发流程](docs/guides/development.md)。

## 许可协议

- **源代码**：采用 **MIT** 许可协议，详见 [LICENSE.txt](LICENSE.txt)。
- **原创纹理与源稿**：`assets/unsuspiciousblock/textures/` 下的原创纹理与 `texture_files/` 中的原创纹理源稿采用 **CC BY 4.0** 许可协议，详见[适用范围与许可全文](common/src/main/resources/assets/unsuspiciousblock/textures/LICENSE-CC-BY-4.0.txt)。允许分享、改编与商业使用，分发时请署名 `meteoritel`，保留版权与许可声明，附上来源与许可链接，并标明改动（[纹理来源](https://github.com/meteoritel/unsuspicious-block) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)）。

## 下载与链接

- [CurseForge](https://www.curseforge.com/minecraft/mc-mods/unsuspicious-block)
- [Modrinth](https://modrinth.com/mod/unsuspicious-block)
- [GitHub 源代码](https://github.com/meteoritel/unsuspicious-block)
- [问题反馈（Issues）](https://github.com/meteoritel/unsuspicious-block/issues)
- [Meteo's UI Kit](https://github.com/meteoritel/meteo-s-ui-kit)
