# 安装与运行环境

> 适用于 Minecraft 1.21.1 和 Unsuspicious Block 1.6.1。

## 运行条件

- **Minecraft**：1.21.1
- **Java**：21
- **加载器**：Fabric Loader 0.17.0 及以上，或 NeoForge 21.1.233 及以上
- **前置依赖**　Fabric 版需安装适用于 Minecraft 1.21.1 的 Fabric API 0.116.x。NeoForge 版无需额外模组。两端均已内嵌 Meteo's UI Kit。

## 单人游戏安装

1. 安装对应的 Fabric 或 NeoForge 游戏版本。
2. 将与加载器匹配的 Unsuspicious Block `.jar` 放入 `.minecraft/mods` 文件夹。
3. Fabric 玩家同时放入对应版本的 Fabric API。
4. 启动 Minecraft 1.21.1，在模组列表中确认模组已加载。

## 多人游戏说明

客户端和服务端都需要安装相同版本的 Unsuspicious Block（`1.6.1`）。如果只有客户端安装，考古笔记同步、解析仪扫描、考古铲取物和淘洗点都无法正常工作。

## 可选联动模组

以下模组均为可选安装，未安装时不影响本模组主流程：

- **JEI** 可查看陶轮台配方、陶罐烧制热源和陶片熔炼配方。在考古笔记中按 `U` / `R` 查用途与配方，或悬停物品按 `C` 跳转查询。
- **REI / EMI**：可查看常规合成与熔炼配方。
- **Jade** 显示已扫描的可疑方块战利品、不可疑方块封存内容、陶罐烧制状态，以及淘洗点的类型、剩余次数和恢复/消失倒计时。
- **Trinkets**（Fabric）或 **Curios**（NeoForge）：为考古笔记、标本箱和猫之瞳提供饰品槽位。
- **Artifacts**：让放入标本箱中的兼容饰品继续生效。
- **Mekanism** 与 **Create** 在 NeoForge 上可分别通过电力熔炼炉和鼓风机烧制陶片。
- **Relics**：在开阔水域使用「泥底打捞」钓鱼时，有 2% 概率额外捞出其饰品；NeoForge 端还收录了部分 Relics 宝箱掉落，并将不同随机属性的同件饰品合并为一个收集条目。
- **Lootr**（仅 NeoForge）：兼容 Lootr 战利品容器与可疑方块。

## 从旧版升级或更换加载器

升级或切换 Fabric / NeoForge 前，建议先备份存档。

- 从 `1.6.0` 或更早版本升级到 `1.6.1` 时，**客户端与服务端须一同升级**。
- 考古笔记的世界战利品追踪规则由 Fabric 和 NeoForge 共用，保存在存档目录下的 `serverconfig/unsuspiciousblock-loot-tracking.json`。首次以 `1.6.1` 打开缺少该文件的 `1.5.2` 或更早版本旧存档时，会自动导入旧版的追踪规则与日志设置；因此如需从旧版切换加载器，请先用原加载器运行 `1.6.1` 打开一次存档完成导入。
- 全局配置（如淘盘参数）与部分可选联动仍由各自加载器管理，详见[联动与设置](zh-Compatibility-and-Settings)。
