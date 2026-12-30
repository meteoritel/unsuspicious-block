# 安装与运行环境

> Minecraft 1.21.1 · Unsuspicious Block `1.6.4` 开发版

## 运行条件

- **Minecraft**：1.21.1
- **Java**：21
- **加载器**：Fabric Loader 0.17.0 及以上，或 NeoForge 21.1.233 及以上
- **前置依赖**：Fabric 版需安装适用于 Minecraft 1.21.1 的 Fabric API 0.116.x。NeoForge 版无需额外模组。两个版本均已内嵌 Meteo's UI Kit。

## 单人游戏安装

1. 安装对应的 Fabric 或 NeoForge 游戏版本。
2. 将与加载器匹配的 Unsuspicious Block `.jar` 放入 `.minecraft/mods` 文件夹。
3. Fabric 玩家同时放入对应版本的 Fabric API。
4. 启动 Minecraft 1.21.1，在模组列表中确认模组已加载。

## 多人游戏说明

客户端和服务端都要安装**相同版本**的 Unsuspicious Block。升级时请同步更新两端，确保考古笔记、扫描、取物和淘洗都能正常工作。

## 可选联动模组

以下模组均为可选安装，未安装时不影响本模组主流程：

- **JEI** 可查看陶轮台配方、陶罐烧制热源和陶片熔炼配方。在考古笔记中按 `U` / `R` 查用途与配方，或悬停物品按 `C` 跳转查询。
- **REI / EMI**：可查看常规合成与熔炼配方。
- **Jade** 显示已扫描的可疑方块战利品、不可疑方块封存内容、陶罐烧制状态，以及淘洗点的类型、剩余次数和恢复/消失倒计时。
- **Trinkets**（Fabric）或 **Curios**（NeoForge）：为考古笔记、标本箱和猫之瞳提供饰品槽位。
- **Artifacts**：让放入标本箱中的兼容饰品继续生效。
- **Mekanism** 与 **Create** 在 NeoForge 上可分别通过电力熔炼炉和鼓风机烧制陶片。
- **Relics**（NeoForge）：在考古笔记中查看部分宝箱的饰品掉落和获取条件。
- **[Lootr](zh-Compatibility-and-Settings#lootr)**（Fabric / NeoForge）：按玩家记录容器、装饰陶罐和可疑方块的战利品。安装前请核对对应加载器的 Lootr 版本。

## 从旧版升级或更换加载器

升级或切换 Fabric / NeoForge 前，建议先备份存档。

- **使用 Lootr 的存档**：升级到 `1.6.4` 时，旧版保存的可疑方块扫描记录和容器中尚未领取的战利品追踪记录不会迁移。升级后，请先重新扫描 Lootr 可疑方块再用考古铲取物。已生成的旧库存要等 Lootr 重新生成战利品后，笔记才会追踪新一批物品。
- **从 `1.5.2` 或更早版本切换加载器**：先用原加载器和新版模组打开一次存档。若存档中还没有 `serverconfig/unsuspiciousblock-loot-tracking.json`，模组会将旧的追踪规则和日志设置导入这个共用文件。完成导入后再切换加载器。
- **淘洗设置**：Fabric 使用全局配置，NeoForge 按存档保存。切换加载器后，请按[联动与设置](zh-Compatibility-and-Settings)核对参数。
