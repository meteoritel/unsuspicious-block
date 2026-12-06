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
    S2 --> S5["构造 CatalogGeneration 及调用索引"]
    S5 --> Pub["绑定已生效配置和签名策略，原子发布目录"]
    Pub --> Queue["在线玩家已解锁表恢复基准需求"]
```

### 核心组件协同规则

- **目录投影**由 `CatalogTopology` 从生效资源和收录根表构建。目录加载从收录根表出发沿原生引用与按需激活的修改器出边做不动点扩张，未落入追踪闭包的表与无关修改器不进入编译和投影；`LootEntryFacts` 仅在存在追踪表时懒加载处理器入口。收录根表、原版及本模组子表、语义不透明表和承担独立目录用途的共享表拥有独立条目。可识别的包装表及第三方注入子树在各宿主下内联，直到遇到保留子表；仅经原生边折叠且无修改器入边的非保留子表直接由宿主投影展开，不重复执行独立投影。管理预览、正式目录与父表求值共用该投影。物理引用图通过显式遍历栈检测原生调用的强连通分量和自环，并保留实际调用位点与生效规则。
- **路径投影**由 `LootTableProjector` 和 `DeclaredInjectionExpansion` 链接可达物品路径。共享子表沿具名调用位点链接，tag 成员在投影时逐个访问。首个保留子表决定导航和入口观测，内联物品按可识别的来源命名空间归属。原生投影和注入展开共享每表与整代工作预算。输入缺口和预算耗尽随目录传播，区分候选集合与获取路径说明的覆盖。
- **展示装配**由 `CatalogDisplayDerivation` 和 `CatalogTableDto.assemble` 读取静态表、约束、输入与测量快照。物品、子表入口、来源分组、场景分支与参数共用这一读模型。
- **完成资格与展示口径分离**：
  - `completionItems()` 按发布代次的目录层级收集来源为 `STATIC` 和 `MOD_INTEGRATION` 的物品签名。受影响的目录子树有候选缺口时，首次奖励等待完整覆盖。路径说明截断且候选齐全时，收集判定照常进行。成功重载后按已有收集记录重新检查。
  - `displayTable()` 优先读取基准测量，其次读取失败状态，最后使用当前静态表；`displayTables()` 发布这一展示读模型给管理解锁。
  - `baselineCounts()` 从已发布展示状态统计待测、已测与失败。静态编译失败单独汇总。
- **Worker 交付与重载生命周期**：玩家查看已解锁表且当前选择为待计算的基准输入时，按需请求加入同一个 `(调用地址, 规范输入)` 任务并提高其优先级。工作器将等待者汇总交付给 `CatalogSimulationSubmission`，目录核对代次、调用地址和规范输入后提交共享基准，`CatalogSimulationDelivery` 当即回传单表结果。目录只在有效资源代次匹配时执行模拟。资源切换后构建失败仍可读取旧快照。旧任务退役并结束在途请求，新资源上的根表追踪暂停，已捕获的延迟结算继续按原归属。资源未切换时，旧目录继续支持追踪与模拟。

## 2. 冻结目录与按需同步

`CatalogGeneration.readSnapshot()` 是完整目录下发与摘要计算的唯一共享快照接口，封装当代冻结线路字节及其 SHA-256 摘要：

- **目录索引**。整代快照提供分类、层级、静态候选与表的初始入口引用。玩家打开表后，服务端根据进度签发可读入口、子调用路径和场景约束。概率和发现项随所选调用的测量单独交付。
- **冻结线路字节**。`JournalCatalogData` 复用 `CatalogStreamCodec`，编码时固化函数树裁剪。公告和分片使用同一快照。客户端验证代次、修订、票据和内容摘要后提交目录索引。 [网络与同步](../foundation/network.md)
- **目录令牌与快照摘要**。代次令牌用于校验单表模拟，完整目录摘要用于校验共享快照。

数据包可在 `data/<namespace>/unsuspiciousblock/loot_invocation_entries/<path>.json` 声明独立抽取入口。文件资源 ID 标识入口，`schema_version` 为 `1`，`table` 指向生效战利品表，`host` 取 `chest`、`brush`、`fishing` 或 `panning`。可选 `tool` 引用默认工具物品。目录按玩家进度签发这些入口，收录范围取自战利品追踪设置。

## 3. 调试命令与目录稳定性

`/usb journal` 的玩家进度由 `JournalCommand` 提供，共享目录维护由 `JournalCatalogCommand` 提供；根 `/usb` 统一检查 OP 2 权限。

- **`catalog rebuild`**：目录所有者忽略旧缓存构建候选。候选成功后清缓存、发布读模型并切换任务，失败时保留已发布读模型和缓存。用 `catalog status` 查询失败状态、队列和目录覆盖。
- **`catalog status`**。显示队列与基准状态，并列出静态编译失败的表及原因。模拟失败详情见服务端日志。
- **构建诊断**。`Loot catalog projection` 的 DEBUG 记录提供投影工作量、额外路径说明工作量、耗时及覆盖原因。按 `generation` 与 `Loot catalog build` 关联，读取根表与闭包规模、修改器按需编译与跳过统计、整代构建耗时和首份目录的线路字节数。
- **`catalog list`**：列出当前静态目录，使用常规名称解析。缺失翻译仍在目录加载结束时集中汇总。
- **`unlock tables <all|table_id>`**：读取启动即完整的静态视图（`staticTables()`）；选择目标为必填项。
- **`unlock items <all|table_id>`**：按当前展示视图解锁本表与后代的去重物品。共享子表只遍历一次，后续求值发现的物品由实际发现或再次执行命令处理。
- **`reset <all|table_id>`**：修改执行玩家的进度，发送全量状态，再清除相应日志。普通解锁使用增量状态同步。
- **执行者**：玩家进度命令要求玩家源，控制台可用 `/execute as <player> run usb journal ...`；目录维护可直接由控制台执行。裸 `/usb` 根据已注册树生成用法导航。

## 4. 相关文档

- [考古笔记系统](../subsystems/journal.md)
- [战利品表系统](../subsystems/loottable.md)
- [战利品表机制细节](loottable-mechanics.md)
- [网络与同步](../foundation/network.md)
