# 领域文档

## 布局与读取

本仓库采用 single-context 布局：

- 根目录 `GLOSSARY.md`：领域术语。
- `docs/adr/`：已确认落地的架构决策；首个 ADR 确认后按 `0001-<slug>.md` 顺序创建。

开始非平凡开发任务前，先阅读 [开发者文档导航](../dev/README.md)。探索领域概念或架构决策时，读取术语表及与当前任务相关的 ADR。

`GLOSSARY.md` 是当前术语事实源。没有与当前任务相关的 ADR 时，直接继续任务；只有确认了需要长期保留的架构取舍才创建 ADR。

## 术语

Issue 标题、重构建议、问题假设及其他输出中的领域概念，使用术语表定义的名称。

需要的概念尚未收录时，先核对项目代码与文档；确有术语缺口时，通过 `domain-modeling` 补充已确认的定义。

## 决策一致性

方案与现行 ADR 冲突时，指出对应文件、冲突点及重新评估理由。

当前实现与机制以 `docs/dev/` 对应权威文档为准。ADR 仅记录已确认落地的决策；过时决策移入 `.local/archive/`，命名与索引更新遵循 [Issue 追踪器](issue-tracker.md)的归档约定。

## 现行 ADR 索引

- [0001 未建模全局修改器存在时发布参考基线概率](../adr/0001-baseline-probability-under-opaque-modifiers.md)
- [0002 条件试探要求显式契约与服务端信任](../adr/0002-automatic-guarded-condition-trials.md)
- [0004 服务端概率缓存收束为单层精简结果缓存](../adr/0004-single-layer-probability-result-cache.md)
- [0006 开发期性能剖析与生产日志采用启动期硬布尔开关隔离](../adr/0006-hard-flag-isolation-for-profiling-logs.md)
- [0007 第三方战利品注入采用三层递进求值与统计自适应黑箱试抽](../adr/0007-tiered-evaluation-and-adaptive-blackbox-probing.md)
- [0008 核心求值引擎保持通用中立，平台层保留公开只读 SPI 与三层来源裁决](../adr/0008-isolated-readonly-spi-for-major-mods.md)
- [0009 第三方战利品注入解析采用深模块边界、按需惰性编码与单现役规范声明](../adr/0009-third-party-loot-parsing-architecture-boundaries.md)
- [0010 未建模修改器不推导最坏情况区间，统一以参考基线与黑箱试抽为准](../adr/0010-no-worst-case-intervals-for-unmodeled-modifiers.md)
- [0011 缓存键按用途只绑定最小语义身份，严禁写入随 JVM 变化的运行时语义](../adr/0011-minimal-semantic-cache-keys.md)
