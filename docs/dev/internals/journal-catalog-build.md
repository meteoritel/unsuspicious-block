# 笔记目录构建细节

> 服务端考古笔记目录的整代构建流程、原子发布与线程模型、冻结快照与哈希同步，以及 `/usb journal` 调试命令边界。
> 本文件不参与主任务导航，由[考古笔记系统](../subsystems/journal.md)与[战利品表系统](../subsystems/loottable.md)按需链接。

## 1. 整代构建流程

入口为 [`ArchaeologyJournalServerCatalog`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/journal/catalog/ArchaeologyJournalServerCatalog.java)，在服务端 `SERVER_STARTED` 阶段调用 `ensureLoaded(server)`：

```mermaid
flowchart TD
    Start["ensureLoaded(server)"] --> Build["buildGeneration(server) 在局部构建整代"]
    Build --> S1["复用本资源代次，编译并投影引用闭包"]
    S1 --> S2["投影目录成员、导航路径和注入来源"]
    S2 --> S5["构造 CatalogGeneration、规范化规则池与完成度预计算索引"]
    S5 --> Pub["绑定已生效配置和签名策略，原子发布目录"]
    Pub --> Queue["在线玩家已解锁表登记入惰性低频预热集合"]
```

### 核心组件协同规则

- **目录投影**由 `CatalogTopology` 从生效资源和收录根表构建。目录加载从收录根表出发沿原生引用与按需激活的修改器出边做不动点扩张，未落入追踪闭包的表与无关修改器不进入编译和投影；`LootEntryFacts` 仅在存在追踪表时懒加载处理器入口。收录根表、原版及本模组子表、语义不透明表和承担独立目录用途的共享表拥有独立条目。可识别的包装表及第三方注入子树在各宿主下内联，直到遇到保留子表；仅经原生边折叠且无修改器入边的非保留子表直接由宿主投影展开，不重复执行独立投影。管理预览、正式目录与父表求值共用该投影。物理引用图的环判定见[战利品表机制](loottable-mechanics.md)。

- **发现子表**由试抽与实机共同提供。生效的具名透传调用保留独立入口，按表 ID 共享进度，调用位置区分修改器、查询表和上下文。入口说明标出发现来源。服务端合并同批变化，待在途玩家请求完成后复用资源快照与编译器重发目录。首次探索发现新边时，新代次签发相应地址后再确认调用向量。`glm inspect`、`glm export-draft` 和条件报告列出来源、模式及动态环停用原因。
- **路径投影与规范化规则池**由 `LootTableProjector` 和 `DeclaredInjectionExpansion` 链接可达物品路径，并向代次级不可变 `NormalizedRulePool` 驻留等价条件节点、函数节点及有序 `int[]` 切片（`IndexSlice`）。标签成员与多父表引用直接复用已驻留切片，注入展开复用目标表规则节点；预算按逻辑展开量扣费，保持候选截断顺序。输入缺口与预算耗尽随目录传播，区分候选集合与获取路径说明的覆盖。
- **展示装配与增量叠加**由 `CatalogDisplayDerivation` 负责：服务端由 `SimulationMeasurement` 直接派生 `ScenarioMeasurementDelta`；客户端将其与 `disabledMods` 叠加到按需加载的 `TableDetailData` 生成单表展示视图。
- **完成资格与展示口径分离**：
  - `CatalogGeneration` 在构代时预计算每表的 `completionItems()`（汇总目录子树 `STATIC` 和带 `countsForCompletion` 的 `MOD_INTEGRATION` 去重签名）与 `candidatesComplete` 标记，供首次完成奖励检查与首屏索引 `CatalogIndexData` 共用。路径说明截断且候选齐全时，收集判定照常进行。成功重载后按已有收集记录重新检查。
  - `displayTable()` 按需从权威静态表与当代基准测量证据派生，不在全服内存中维护多份重复表定义；`displayTables()` 供管理解锁读取。
  - `baselineCounts()` 与 `/usb journal catalog status` 汇总待预热、排队在途、测量磁盘命中、已测、待测与失败状态。静态编译失败单独汇总。
- **惰性预热、点开加速与重载生命周期**：登录、目录重载与脏表更新仅向预热集合登记表 ID（新解锁优先，其次按最近遇到表顺序）。高优队列空闲时，Worker 在温和的单 tick 预热预算内按低优水位连续惰性绑定表并优先查场景测量磁盘区直接发布基准，未命中则入 `LOW` 队列推进。玩家打开某表时立刻高优绑定、查当代内存与符合准入条件的磁盘证据，未命中则合并或提升为 `HIGH` 队列加速计算，完成时经 `CatalogSimulationDelivery` 单播 `ScenarioMeasurementDelta`。目录只在有效资源代次匹配时执行模拟；资源切换后旧任务退役并结束在途请求。

## 2. 冻结索引、按表详情与内容寻址同步

`CatalogGeneration.readSnapshot()` 是首屏目录索引冻结与摘要计算的唯一共享入口，封装当代压缩后的 `CatalogIndexData` 线路字节及未压缩规范正文的 SHA-256：

- **四层读模型与确定性内容摘要**。整代首屏快照仅携带分类结构、表拓扑、轻量物品摘要（含直属与完成资格标记）、初始入口与每张表静态详情的确定性 SHA-256 摘要，索引正文摘要可跨目录代次复用。单表 `TableDetailData` 从 `rulePool().tableView(table)` 按需冻结并受 64 MiB LRU 缓存复用。概率与运行时发现沿 `ScenarioMeasurementDelta` 单独单播。
- **流式压缩与本地缓存**。`CatalogReadSnapshot` 经 `JournalWireCompression` 边编码边计算未压缩规范正文的 SHA-256 并流式压缩；客户端按索引摘要与表详情摘要优先命中 `<gameDir>/usb_client_data/usb_cache/catalog/` 本地缓存，仅未命中或变更表向服务端分片拉取。[网络与同步](../foundation/network.md)
- **目录令牌与快照摘要**。代次令牌用于校验单表模拟与详情请求，未压缩正文 SHA-256 用于校验本地与网络交付的内容完整性。

数据包可在 `data/<namespace>/unsuspiciousblock/loot_invocation_entries/<path>.json` 声明独立抽取入口。文件资源 ID 标识入口，`schema_version` 为 `1`，`table` 指向生效战利品表，`host` 取 `chest`、`brush`、`fishing` 或 `panning`。可选 `tool` 引用默认工具物品。目录按玩家进度签发这些入口，收录范围取自战利品追踪设置。

## 3. 调试命令与目录稳定性

`/usb journal` 的玩家进度由 `JournalCommand` 提供，共享目录维护由 `JournalCatalogCommand` 提供；根 `/usb` 统一检查 OP 2 权限。

- **`catalog rebuild`**：目录所有者忽略旧缓存构建候选。候选成功后清空场景测量、黑箱试抽与发现边缓存区，发布读模型并切换任务。候选构建失败时继续使用已发布读模型和缓存。实机观测按独立的规则结构指纹校验。用 `catalog status` 查询待预热、在途基准、测量磁盘命中、队列和目录覆盖。
- **`catalog status`**。显示待预热、队列、测量磁盘命中与基准状态，并列出静态编译失败的表及原因。模拟失败详情见服务端日志。
- **构建诊断**。`Loot catalog projection` 的 DEBUG 记录提供投影工作量、额外路径说明工作量、耗时及覆盖原因。启动期剖析开关、缓存汇总和日志分级见[调度与性能观测](loottable-mechanics.md#4-调度与性能观测)。
- **`catalog list`**：列出当前静态目录，使用常规名称解析。缺失翻译仍在目录加载结束时集中汇总。
- **`unlock tables [all|table_id]`**：读取启动即完整的静态视图（`staticTables()`）；省略最后一个参数时默认为 `all`。
- **`unlock items [all|table_id]`**：按当前展示视图解锁本表与后代的去重物品；省略最后一个参数时默认为 `all`。共享子表只遍历一次，后续求值发现的物品由实际发现或再次执行命令处理。
- **`reset [all|table_id]`**：修改执行玩家的进度，发送全量状态，再清除相应日志；省略最后一个参数时默认为 `all`。普通解锁使用增量状态同步。
- **执行者**：玩家进度命令要求玩家源，控制台可用 `/execute as <player> run usb journal ...`；目录维护可直接由控制台执行。裸 `/usb` 根据已注册树生成用法导航。

## 4. 相关文档

- [考古笔记系统](../subsystems/journal.md)
- [战利品表系统](../subsystems/loottable.md)
- [战利品表机制细节](loottable-mechanics.md)
- [网络与同步](../foundation/network.md)
