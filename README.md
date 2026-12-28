# Unsuspicious Block

[![Minecraft 1.21.1](https://img.shields.io/badge/Minecraft-1.21.1-62B47A?style=flat-square)](https://www.minecraft.net/)
[![Loaders](https://img.shields.io/badge/Loaders-Fabric%20%7C%20NeoForge-3B82F6?style=flat-square)](#运行环境与依赖)
[![Version 1.6.2](https://img.shields.io/badge/Baseline-1.6.2-F59E0B?style=flat-square)](CHANGELOG.md)
[![Java 21](https://img.shields.io/badge/Java-21-ED8B00?style=flat-square)](#运行环境与依赖)
[![Code License: MIT](https://img.shields.io/badge/Code-MIT-0EA5E9?style=flat-square)](LICENSE.txt)
[![Textures: CC BY 4.0](https://img.shields.io/badge/Textures-CC%20BY%204.0-8B5CF6?style=flat-square)](common/src/main/resources/assets/unsuspiciousblock/textures/LICENSE-CC-BY-4.0.txt)

**简体中文** · [English](README_EN.md) · [玩家 Wiki](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Home) · [CurseForge](https://www.curseforge.com/minecraft/mc-mods/unsuspicious-block) · [Modrinth](https://modrinth.com/mod/unsuspicious-block)

**Unsuspicious Block** 是一款面向 Minecraft `1.21.1`（Fabric / NeoForge）的考古探索与发现记录模组。模组围绕“先扫描、再发掘、可查阅”的考古体验，提供可疑方块透视扫描与快速发掘工具、可模拟掉落概率并记录坐标的考古笔记，同时扩展了水域与下界淘洗、制陶、远古植物及遗迹重生成等玩法。

![Unsuspicious Block 玩法概览：使用可疑解析仪范围扫描可疑方块并展示 HUD 汇总与目标详情](docs/image/readme/overview.png)

## 运行环境与依赖

| 项目 | 要求 |
|---|---|
| Minecraft | `1.21.1` |
| 基准版本 | `1.6.3` |
| 加载器 | Fabric Loader `0.17.0+` / NeoForge `21.1.233+` |
| Java | `21` |
| 多人游戏 | 客户端与服务端均需安装相同版本 |

- **Fabric** 需安装适用于 Minecraft 1.21.1 的 [Fabric API](https://modrinth.com/mod/fabric-api) 0.116.x。
- **NeoForge**：无额外必需依赖。
- **界面依赖库**：模组使用 [Meteo's UI Kit](https://github.com/meteoritel/meteo-s-ui-kit)，发行版 JAR 已内嵌该库，玩家无需单独下载安装。

详细联动规则、默认按键与配置文件位置见 Wiki 的[联动与设置](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Compatibility-and-Settings)。

## 文档与开发

- **玩家指南**：[玩家 Wiki](https://github.com/meteoritel/unsuspicious-block/wiki/zh-Home)（安装、快速上手、各系统玩法与常见问题；仓库内源文件见 [docs/wiki/zh-Home.md](docs/wiki/zh-Home.md)）
- **数据包扩展**：[考古笔记目录分类格式](docs/api/journal-categories.md)（面向数据包与整合包作者）
- **开发者文档**：[开发导航](docs/dev/README.md)（`common` / `fabric` / `neoforge` 同源架构、子系统设计、SPI 抽象与开发流程）
- **版本记录**：[更新日志](CHANGELOG.md)（各版本新增内容、变更与修复）

### 从源码构建

安装 **JDK 25** 运行 Gradle，使用 **JDK 21** 编译模组和启动 Minecraft。若 JDK 安装在自定义目录，请按[开发流程](docs/guides/development.md)配置路径。在仓库根目录构建全部模块。

```bash
./gradlew build
```

在 Windows PowerShell 中按[UI Kit 依赖环境](docs/dev/foundation/architecture.md#45-meteos-ui-kit-依赖环境)选择仓库并构建。Alpha 版使用本机专用 Maven 目录。开发环境与检查顺序见[开发流程](docs/guides/development.md)。

## 许可协议

- **源代码**：采用 **MIT** 许可协议，详见 [LICENSE.txt](LICENSE.txt)。
- **原创纹理与源稿**：`assets/unsuspiciousblock/textures/` 下的原创纹理与 `texture_files/` 中的原创纹理源稿采用 **CC BY 4.0** 许可协议，详见[适用范围与许可全文](common/src/main/resources/assets/unsuspiciousblock/textures/LICENSE-CC-BY-4.0.txt)。允许分享、改编与商业使用，分发时请署名 `meteoritel`，保留版权与许可声明，附上来源与许可链接，并标明改动（[纹理来源](https://github.com/meteoritel/unsuspicious-block) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)）。

## 下载与链接

- [CurseForge](https://www.curseforge.com/minecraft/mc-mods/unsuspicious-block)
- [Modrinth](https://modrinth.com/mod/unsuspicious-block)
- [GitHub 源代码](https://github.com/meteoritel/unsuspicious-block)
- [问题反馈（Issues）](https://github.com/meteoritel/unsuspicious-block/issues)
- [Meteo's UI Kit](https://github.com/meteoritel/meteo-s-ui-kit)
