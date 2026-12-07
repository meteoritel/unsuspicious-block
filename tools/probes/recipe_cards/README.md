# JEI 配方卡片

`recipe-card-export` 从隔离 NeoForge 客户端读取实际 JEI 布局，由探针桥接中的 JEI 插件在帧末离屏绘制。Python 串行导出 PNG 和清单，产物可用于 Wiki 排版。

```powershell
python tools/probes/run.py --background --only recipe-card-export --artifact build/probes/artifact.json --language en_us --language zh_cn
```

- `--recipe-card-namespace` 默认 `unsuspiciousblock`，传 `"*"` 查询全部。`--recipe-card-category` 和 `--recipe-card` 接收 JEI 分类 ID 和配方 ID。各参数可重复，同一维度取并集，跨维度取交集。匿名配方按分类命名空间匹配。
- `--recipe-card-scale` 默认三倍整数像素，保持 JEI 原生逻辑布局。`--recipe-card-variant` 默认选择第一个候选。每个槽位按原候选顺序取模，动态产物随展示输入更新。
- `--recipe-card-sealing-previews` 补齐符合筛选条件的沙子和沙砾封装示例。工具使用游戏实际配方试合成钻石并核对容器内容，再把代表材料和产物交给 JEI。
- `--recipe-card-mekanism <jar>` 将指定的 Mekanism NeoForge JAR 加入对应会话的两端，复现配方联动。

运行器使用 `--artifact` 指定的宿主发布物构建 `usb_probe_bridge`，并为导出客户端单独装入 JEI。会话 `manifest.json` 的 `probeBridge` 与 `clientDependencies` 分别记录桥接与 JEI 产物。

AutoJS 通过 `Probe.recipeCardBegin` 建立清单，以 `Probe.recipeCardStep` 分批推进扫描，以 `Probe.recipeCardPage` 读取条目。提交后使用 `Probe.recipeCardStatus` 按原请求 ID 查询状态。JEI runtime 重载时，旧清单及待绘制请求失效，已进入写盘阶段的请求仍会发布终态。

每个语言会话的 `recipe-cards/` 保存 PNG 与 `recipe-cards.json`，`probe-run.json` 通过 `recipeCardManifest` 关联清单。清单记录配方身份、请求 ID、状态、语言、原始像素尺寸、实际展示槽位与 PNG 摘要。匿名位置在当前 JEI 清单中有效。导出写入新会话，传输异常只查询原请求 ID。中断时可从清单查看已完成的图片和最后的请求状态。

卡片保留 JEI 画框、数量、槽位、动态产物与模型画面。适合工作台、可替代材料、陶轮等布局。动画、颜色、裁切与 Wiki 排版由使用者复核。工具输出错误日志带 `[usb_probe_bridge]` 标记。

场景选跑与报告见 [NeoForge 探针](../README.md)。
