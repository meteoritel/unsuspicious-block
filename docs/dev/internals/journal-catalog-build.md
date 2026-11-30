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
    S2 --> S3["约束目录规划与预算诊断"]
    S3 --> S4["计算每表 SHA-256 哈希"]
    S4 --> S5["构造 CatalogGeneration，恢复有效基准缓存"]
    S5 --> Pub["绑定已生效配置和签名策略，原子发布目录"]
    Pub --> Queue["在线玩家已解锁表恢复基准需求"]
```

### 核心组件协同规则

- **目录投影**由 `CatalogTopology` 从生效资源和收录根表构建。收录根表、原版及本模组子表、语义不透明表和承担独立目录用途的共享表拥有独立条目。可识别的包装表及第三方注入子树在各宿主下内联，直到遇到保留子表。管理预览、正式目录与父表求值共用该投影。物理引用图提供循环检测、子树哈希和完整规则。
- **声明注入展开**以 `LootTableProjector` 和 `DeclaredInjectionExpansion` 共同链接可达物品路径。完整条件、幸运约束和函数链随路径传递，首个保留子表决定导航和入口观测。内联物品按可识别的来源命名空间归属，同宿主下超过四种静态签名的来源取得网格分组。
- **展示装配**由 `CatalogDisplayDerivation` 和 `CatalogTableDto.assemble` 读取静态表、约束、输入与测量快照。物品、子表入口、来源分组、场景分支与参数共用这一读模型。
- **完成资格与展示口径分离**：
  - `staticTables()` / `staticTable()` 与 `tracked()` 提供完整声明候选；`completionItems()` 按发布代次的目录层级与物品签名形成完成资格，只接受 `STATIC` 和 `MOD_INTEGRATION` 来源。
  - `displayTable()` 优先读取基准测量，其次读取失败状态，最后使用当前静态表；`displayTables()` 发布这一展示读模型给管理解锁。
  - `baselineCounts()` 依据约束目录和结果 overlay 分别统计待测、已测、失败与机制未解析的表。
- **Worker 交付与重载生命周期**：玩家查看已解锁表且当前选择为待计算的基准输入时，按需请求加入同一个 `(表, 输入)` 任务并提高其优先级。工作器将等待者汇总交付给 `CatalogSimulationSubmission`，目录校验代次、表哈希和输入后提交共享基准，`CatalogSimulationDelivery` 当即回传单表结果。队列排空后公告完整目录身份。目录只在有效资源代次匹配时执行模拟。资源切换后构建失败仍可读取旧快照。旧任务退役并结束在途请求，新资源上的根表追踪暂停，已捕获的延迟结算继续按原归属。资源未切换时，旧目录继续支持追踪与模拟。

## 2. 冻结目录与按需同步

`CatalogGeneration.readSnapshot()` 是完整目录下发与摘要计算的唯一共享快照接口，封装了当前 `generation`、`overlayRevision`、冻结线路字节及其 SHA-256 摘要：

- **完整静态成员**：每次冻结以静态目录中的表 ID 取展示视图。首次同步即可取得分类、层级、静态候选和折叠签名的依据，后续求值补充概率和新增产物。计算失败的表保留候选与获取规则。
- **锁与缓存失效**。模拟 overlay 提交与快照捕获使用同一把锁。每次基准提交推进 `overlayRevision`，下次公告或请求时冻结该版本。
- **冻结线路字节**。`JournalCatalogData` 复用 `CatalogStreamCodec`，编码时固化函数树裁剪。公告和分片使用同一快照。客户端验证代次、修订、票据和内容摘要后提交目录与场景选项。 [网络与同步](../foundation/network.md)
- **两级摘要**。每表内容哈希用于单表模拟的结果准入，完整目录摘要用于校验共享快照。

## 3. 调试命令与目录稳定性

`/usb journal` 的玩家进度由 `JournalCommand` 提供，共享目录维护由 `JournalCatalogCommand` 提供；根 `/usb` 统一检查 OP 2 权限。

- **`catalog rebuild`**：目录所有者忽略旧缓存构建候选。候选成功后清缓存、发布读模型并切换任务，失败时保留已发布读模型和缓存。用 `catalog status` 查询失败状态、队列和目录覆盖。
- **`catalog status`**：显示队列状态与四种基准终态计数。失败原因见服务端模拟日志，机制不可用原因见目录构建日志。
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
