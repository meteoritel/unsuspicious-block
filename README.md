# Unsuspicious Block

[![Minecraft 1.21.1](https://img.shields.io/badge/Minecraft-1.21.1-62B47A?style=flat-square)](https://www.minecraft.net/)
[![Loaders](https://img.shields.io/badge/Loaders-Fabric%20%7C%20NeoForge-3B82F6?style=flat-square)](#运行环境与依赖)
[![Development 1.6.4](https://img.shields.io/badge/Development-1.6.4-F59E0B?style=flat-square)](gradle.properties)
[![Java 21](https://img.shields.io/badge/Java-21-ED8B00?style=flat-square)](#运行环境与依赖)
[![Code License: MIT](https://img.shields.io/badge/Code-MIT-0EA5E9?style=flat-square)](LICENSE.txt)
[![Textures: CC BY 4.0](https://img.shields.io/badge/Textures-CC%20BY%204.0-8B5CF6?style=flat-square)](common/src/main/resources/assets/unsuspiciousblock/textures/LICENSE-CC-BY-4.0.txt)

**简体中文** · [English](README_EN.md) · [玩家 Wiki](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Home) · [CurseForge](https://www.curseforge.com/minecraft/mc-mods/unsuspicious-block) · [Modrinth](https://modrinth.com/mod/unsuspicious-block)

**Unsuspicious Block** 为 Minecraft `1.21.1`（Fabric / NeoForge）扩展了考古玩法。用可疑解析仪看清沙砾里埋着什么，再用考古铲直接取出。考古笔记会记下发现地点和获得数量，还能模拟换用不同装备、改变幸运值后的掉落概率。

![Unsuspicious Block 玩法概览：使用可疑解析仪范围扫描可疑方块并展示 HUD 汇总与目标详情](docs/image/readme/overview.png)

## 快速上手

1. 用**一本书和一把刷子**合成[考古笔记](docs/wiki/zh-Archaeology-Journal.md)，随身携带时按 `C` 打开。
2. 在古迹废墟刷拭可疑方块，或到河边[淘洗](docs/wiki/zh-Fishing-and-Panning.md)，寻找制作解析仪所需的古代金币。
3. 双持[可疑解析仪与考古铲](docs/wiki/zh-Reader-and-Shovel.md)，对未扫描的可疑方块右键一次查看物品，再右键一次取出。按 `V` 切换扫描范围，按 `H` 显示或隐藏扫描面板。

回到基地后，可以用[纹饰陶轮台](docs/wiki/zh-Pottery-Wheel.md)复制陶片，拼好陶罐后放在热源上方烧制。成熟的[咕噜荆芥](docs/wiki/zh-Purrmint.md)能驱避苦力怕和幻翼，还能吸引猫咪来打盹。[回溯粉](docs/wiki/zh-Spark-and-Rewind-Dust.md)能让遗迹在原址重新生成，也会覆盖范围内的玩家建筑。

## 运行环境与依赖

| 项目 | 要求 |
|---|---|
| Minecraft | `1.21.1` |
| 开发版本 | `1.6.4` |
| 加载器 | Fabric Loader `0.17.0+` / NeoForge `21.1.233+` |
| Java | `21` |
| 多人游戏 | 客户端与服务端均需安装相同版本 |

- **Fabric** 需安装适用于 Minecraft 1.21.1 的 [Fabric API](https://modrinth.com/mod/fabric-api) 0.116.x。
- **NeoForge**：无额外必需依赖。
- **界面依赖库**：模组使用 [Meteo's UI Kit](https://github.com/meteoritel/meteo-s-ui-kit)，发行版 JAR 已内嵌该库，玩家无需单独下载安装。

**Lootr 联动**：Fabric 和 NeoForge 均支持按玩家记录战利品。升级到 `1.6.4` 后，请重新扫描 Lootr 可疑方块。旧库存的待领取记录不会迁移，详见[安装与升级](docs/wiki/zh-Installation.md)和[联动版本要求](docs/wiki/zh-Compatibility-and-Settings.md#lootr)。

## 文档与开发

- **玩家指南**：[快速上手](docs/wiki/zh-Getting-Started.md) · [各系统玩法](docs/wiki/zh-Home.md) · [联动、按键与设置](docs/wiki/zh-Compatibility-and-Settings.md) · [常见问题](docs/wiki/zh-FAQ.md)
- **数据包扩展**：[考古笔记目录分类格式](docs/api/journal-categories.md) · [战利品规则声明](docs/api/loot-rule-declarations.md)
- **开发者文档**：[开发导航](docs/dev/README.md)（`common` / `fabric` / `neoforge` 同源架构、子系统设计、SPI 抽象与开发流程）
- **版本记录**：[更新日志](CHANGELOG.md)（各版本新增内容、变更与修复）

### 从源码构建

安装 **JDK 25** 运行 Gradle，使用 **JDK 21** 编译模组和启动 Minecraft。若 JDK 安装在自定义目录，请按[开发流程](docs/guides/development.md)配置路径。在仓库根目录执行以下命令（Windows PowerShell 使用 `.\gradlew.bat build`）。

```bash
./gradlew build
```

Gradle 默认从远程 Maven 仓库获取 Meteo's UI Kit。使用该库的 Alpha 版时，请按 [UI Kit 依赖环境](docs/dev/foundation/architecture.md#45-meteos-ui-kit-依赖环境)配置本地仓库。

## 许可协议

- **源代码**：采用 **MIT** 许可协议，详见 [LICENSE.txt](LICENSE.txt)。
- **原创纹理与源稿**：`assets/unsuspiciousblock/textures/` 下的原创纹理与 `texture_files/` 中的原创纹理源稿采用 **CC BY 4.0** 许可协议，详见[适用范围与许可全文](common/src/main/resources/assets/unsuspiciousblock/textures/LICENSE-CC-BY-4.0.txt)。允许分享、改编与商业使用，分发时请署名 `meteoritel`，保留版权与许可声明，附上来源与许可链接，并标明改动（[纹理来源](https://github.com/meteoritel/unsuspicious-block) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)）。

## 下载与链接

- [CurseForge](https://www.curseforge.com/minecraft/mc-mods/unsuspicious-block)
- [Modrinth](https://modrinth.com/mod/unsuspicious-block)
- [GitHub 源代码](https://github.com/meteoritel/unsuspicious-block)
- [问题反馈（Issues）](https://github.com/meteoritel/unsuspicious-block/issues)
- [Meteo's UI Kit](https://github.com/meteoritel/meteo-s-ui-kit)
