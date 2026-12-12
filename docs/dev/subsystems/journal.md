# 考古笔记系统

> `core/journal/` 包的架构：服务端目录构建流程、玩家进度持久化、战利品发现追踪结算及双端状态同步。
> 本文件是考古笔记子系统的技术路线入口。底层表解析、签名与概率模拟见[战利品表系统](loottable.md)；日志分片存储与保留策略见[考古日志存储与迁移](../internals/journal-log-storage.md)；追踪上下文与宿主结算链见[战利品追踪核心数据流](../internals/journal-tracking.md)；目录整代构建细则见[笔记目录构建细节](../internals/journal-catalog-build.md)。

## 1. 代码地图

| 层 | 位置 |
|---|---|
| 生命周期入口 | `core/journal/JournalPlayerDataService.java`（服务端启停、登录/退出、重生与迁移统一协调） |
| 目录构建 | `core/journal/catalog/`：`ArchaeologyJournalServerCatalog`、`ArchaeologyJournalCatalog`、`LootTableAnalysisSession`、`CatalogGeneration`、`CatalogReadSnapshot`、`JournalCategoryLoader` |
| 玩家状态 | `core/journal/state/`：`ArchaeologyJournalState`、`ArchaeologyJournalStateHolder`、`ArchaeologyJournalLogState`、`JournalLogMutation`、`ExcavationLogEntry`、`LootSourceType` |
| 数据迁移 | `core/journal/migration/`：`JournalDataMigrationManager`、`JournalDataVersion`、`JournalNbtMigrator`、`LegacyJournalLogAccess` |
| 战利品追踪 | `core/journal/tracking/`：`LootCapture`、`LootTrackingContext(+Holder)`、`LootSession`、`ArchaeologyLootRuntimeTracker`、`RecentLootTableService`、`ContainerTrackingService`、`DecoratedPotTrackingService`、`MenuTrackingSnapshot(Service)`、`WorldContextResolver`、`JournalLogRecorder`、`ArchaeologyChallengeChecker`、`JournalCompletionRewardChecker`、`PendingJournal`、`ContainerLootTracking`、`BrushableTracking`、`event/`、`settlement/` |
| 日志存储与同步 | `core/world/JournalLogStorage.java`（分片权威存储）、`core/world/JournalLogSavedData.java`（旧单文件迁移读桥）、`core/journal/sync/ArchaeologyJournalLogSyncSession(Holder)` |
| 网络处理 | `core/network/journal/`（各 Handler；Payload 定义见[网络与同步](../foundation/network.md)） |
| 数据资源 | `data/<namespace>/journal_categories/*.json`（目录分类规则，支持任意命名空间扩展） |
| 调试命令 | `core/command/JournalCommand.java`（玩家进度）、`JournalCatalogCommand.java`（共享目录维护）；语法与同步见[目录构建细节](../internals/journal-catalog-build.md) |
| Mixin | `PlayerDataMixin`、`ServerPlayerDataMixin`、`NestedLootTableMixin`、`container/*`、`FishingHookMixin`（清单见[Mixin 边界与接线](../foundation/mixin.md)） |
| 平台差异 | 无核心分叉（各平台触发事件均转交同一份 `common` 追踪实现） |

## 2. 核心数据流

### 2.1 目录构建与惰性预热

```mermaid
flowchart LR
    Start["SERVER_STARTED"] --> Load["ArchaeologyJournalServerCatalog.ensureLoaded"]
    Load --> Build["快照全表 → 建图 → 编译 → 规范化规则池投影"]
    Build --> Pub["原子发布目录并公告索引摘要"]
    Pub --> Browse["客户端按摘要命中本地缓存或拉取压缩索引"]
    Pub --> Prewarm["空闲 tick 低频预热已解锁表 (恢复场景测量 / 低优入队)"]
    Browse --> Open["打开表按需拉取静态详情并高优查测量与黑箱证据"]
    Open --> Delta["按调用单播 ScenarioMeasurementDelta"]
```

### 2.2 战利品发现与结算

```mermaid
flowchart TD
    Cap["LootCapture.capture / submitFinal (资格、签名与会话管理)"] --> Ctx["LootTrackingContextHolder (ThreadLocal 根表与子表调用栈)"]
    Ctx --> Sub["LootTrackingEvents.submit(session, counts, 结算目标)"]
    Sub --> S1["1. unlockSession：解锁战利品表与物品"]
    S1 --> S2["2. recordFirstUnlock：记录首次发现元数据"]
    S2 --> S3["3. settle：立即写日志 / 暂存宿主待定日志"]
    S3 --> S4["4. 考古挑战成就判定"]
    S4 --> S5["5. 100% 完成奖励判定"]
```

### 2.3 双端同步概览

```mermaid
flowchart LR
    Join["玩家登录"] --> Service["JournalPlayerDataService.onPlayerJoined (恢复分片 → 迁移旧数据 → 依序全量下发)"]
    Run["运行时变更"] --> Modes["三种同步路径：1. 进度 revision + 脏表增量同步；2. 目录 SHA-256 哈希按需重拉；3. 日志分片会话快照"]
```

目录索引下发与摘要计算共同读取 `CatalogGeneration.readSnapshot()` 的冻结压缩快照；单表静态详情按表惰性冻结复用，与客户端本地内容缓存共享未压缩规范正文的 SHA-256（见[笔记目录构建细节](../internals/journal-catalog-build.md)）。

## 3. 关键类

| 类 | 职责 |
|---|---|
| `JournalPlayerDataService` | 玩家笔记数据生命周期入口：服务端启停与 tick、登录恢复、退出落盘与重生复制 |
| `ArchaeologyJournalServerCatalog` | 服务端目录入口：构建、模拟调度、缓存恢复与查询索引 |
| `CatalogGeneration` | 一代目录不可变规范化规则池、静态表与完成度预计算索引、按表详情缓存、以及当代测量快照容器 |
| `JournalLogMutation` | 日志变更领域意图（即时/延迟策略）与失败时的同对象恢复 |
| `ArchaeologyJournalState` | 玩家进度核心模型（表/物品解锁状态、最近遇到表、`revision`、脏表集合） |
| `LootTrackingContext` | 描述单次抽取的根表、来源、位置与子表栈的不可变记录 |
| `LootSession` | 单次抽取会话，由 `complete(...)` 生成 `Commit` 提交给事件链 |
| `LootTrackingEvents` | 战利品追踪事件总线与兼容订阅入口 |
| `LootSettlementTarget` | sealed 结算目标（`IMMEDIATE` 立即写入 / `Deferred` 延迟暂存） |
| `JournalLogStorage` | 按玩家 UUID 与表 ID 哈希分片的服务端权威日志存储 |
| `JournalDataVersion` / `JournalNbtMigrator` | 各 NBT 格式独立版本轴、存储布局版本与连续升级迁移链 |
| `ArchaeologyJournalClientState` | 客户端单一目录索引、进度与版本化投影/搜索读模型（`JournalCatalogIndex`），以及解锁与完成通知分发 |
| `JournalClientConnection` / `ScenarioSession` | 客户端连接生命周期与场景交互入口；页面快照、草稿提交和局部刷新见[笔记 GUI 内部机制](../internals/journal-ui-internals.md#4-场景条件页与文档动作) |

## 4. 目录构建与分类规则

服务端启动后由 [`ArchaeologyJournalServerCatalog.ensureLoaded`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/journal/catalog/ArchaeologyJournalServerCatalog.java) 完成整代构建与原子发布；并发发布、冻结快照与调试命令口径见[笔记目录构建细节](../internals/journal-catalog-build.md)。

目录分类结构（`CatalogGeneration.structure()`）由 [`JournalCategoryLoader`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/journal/catalog/JournalCategoryLoader.java) 扫描所有命名空间的 `data/<namespace>/journal_categories/` 加载，数据格式规范见[笔记分类格式](../../api/journal-categories.md)。

## 5. 玩家进度状态

### 5.1 状态模型 (`ArchaeologyJournalState`)

[`ArchaeologyJournalState`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/journal/state/ArchaeologyJournalState.java) 采用三层进度映射，物品键使用 `LootResultSignature.toStoredKey()` 区分不同组件变体（实例态组件自动退化为 `PLAIN`，见[战利品表系统](loottable.md)）：

```mermaid
classDiagram
    class ArchaeologyJournalState {
        +Map~TableId, TableProgress~ tables
        +Map~TableId, Order~ recentLootTables
        +long recentSequence
        +long revision
        +Set~TableId~ dirtyTables
    }
    class TableProgress {
        +boolean unlocked
        +boolean completionRewardClaimed
        +Map~sigKey, ItemProgress~ items
    }
    class ItemProgress {
        +boolean unlocked
        +long count
    }
    ArchaeologyJournalState "1" *-- "*" TableProgress : tables
    TableProgress "1" *-- "*" ItemProgress : items
    note for ArchaeologyJournalState "recentLootTables 最多保留 128 个唯一表；revision 为增量同步版本号"
```

父表完成度涵盖其全部后代表物品，并按物品签名去重统计。

### 5.2 持久化与最近记录

- **玩家 NBT 挂载**：通过 `ArchaeologyJournalStateHolder` 与 `PlayerDataMixin` / `PlayerDataLifecycle` 附加在 `ServerPlayer` 上；`ServerPlayerDataMixin` 在玩家重生时协调进度复制并保留日志共享状态引用。
- **格式迁移**：旧版字段迁移统一由 `JournalDataVersion` 与 `JournalNbtMigrator` 执行（见[本地持久化与数据迁移](../foundation/persistence.md)），状态类反序列化只解析当前字段。
- **最近遇到表 (`RecentLootTableService`)**：仅在开启容器、刷拭或用考古铲取出可疑方块物品、钓鱼收杆或打破战利品陶罐时更新容量为 `128` 的 LRU 映射（不创建 `LootSession`，跳过 `entities/` 与 `blocks/` 路径）。

### 5.3 增量同步 (`revision` + 脏表)

- 业务修改仅调用 `markDirty(tableId)` 登记脏表，**不立即递增 `revision`**。
- 发布时调用 `drainDirtyTables()`，将同批脏表合为一个修订。客户端按已提交修订识别间隙。
- 客户端 `mergeFromIncremental` 采用**服务端权威语义**，直接以增量条目覆盖本地条目；全量重置（`clear` / `removeTable`）同样递增 `revision` 并触发全量下发。

## 6. 日志存储与追踪链路

- **分片存储与保留策略**：日志以按玩家 UUID、表 SHA-256 分片压缩存储在 `<world>/data/unsuspiciousblock/journal_logs/` 下，支持延迟写盘（每 200 tick 最多提交 4 个分片）、每表保留上限与注解保护（详见[考古日志存储与迁移](../internals/journal-log-storage.md)）。
- **捕获与命名结算链**：通过 `LootCapture` 统一资格与作用域管理、经 `LootTrackingEvents` 按固定顺序执行解锁、首记、结算、挑战与奖励步骤，并在容器与可疑方块上使用 `Deferred` 待定日志直到物品真正被玩家取走（详见[战利品追踪核心数据流](../internals/journal-tracking.md)）。

## 7. 加入时同步序列

玩家加入世界时，[`JournalPlayerDataService.onPlayerJoined`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/journal/JournalPlayerDataService.java) 按严格顺序恢复与下发数据：

```mermaid
flowchart TD
    Join["onPlayerJoined(player)"] --> Restore["1. restoreLogState (按已提交索引恢复日志并回放排队变更)"]
    Restore --> Migrate["2. JournalDataMigrationManager.migratePlayerData (旧 NBT 日志提交至分片 + 对齐旧进度签名)"]
    Migrate --> Net["3. ArchaeologyJournalNetwork.syncPreparedPlayerOnJoin"]
    Net --> S1["JournalLogHandler.syncLogSummary (个人日志摘要)"]
    S1 --> S2["JournalCatalogHandler.announce (共享目录身份)"]
    S2 --> S3["LootTableManagementHandler.syncNames (补充表名)"]
    S3 --> S4["JournalStateHandler.syncStateFull (全量解锁进度)"]
    S4 --> S5["JournalCompletionRewardChecker.checkAndRewardAll"]
    S5 --> S6["ArchaeologyChallengeChecker.checkAndGrantAll"]
```

服务端在准备进度基线后检查奖励与成就。客户端等待目录提交后解析完成奖励的表名，目录传输失败时使用表 ID 路径。

### 运行时同步场景一览

| 同步类型 | 触发时机 | 同步机制 |
|---|---|---|
| 进度增量 | `drainDirtyTables` | `revision` + 脏表增量（客户端检测到间隙后主动申请全量） |
| 进度基线 | 登录、重同步、重置或移除表 | 有界分片，完整后按修订提交 |
| 共享目录 | 目录公告或场景状态过期 | 公告索引摘要与代次；客户端优先命中本地内容缓存，未命中时拉取压缩分片索引；单表详情按表摘要缓存并按需分片拉取 |
| 日志摘要和详情 | 登录、打开或切换日志页 | 登录发布统计和表摘要，选中表历史按查询票据与修订提交 |
| 日志编辑 | 保存备注、删除或修改保留策略 | 回执关联请求和已接受的日志修订，客户端直接应用增删及统计 |
| 扫描结果 | 可疑解析仪扫描 | 单次扫描汇总与目标坐标下发 |
| 完成奖励 | 某张表解锁度达 100% | 发放古代金币并发送一次性完成通知 |

全部 Payload 声明及线路字节上限（如分片 `128 KiB`、单表限制等）以[网络与同步](../foundation/network.md)为权威。

## 8. 客户端接入概要

服务端按生效身份策略投影个人进度，策略变化时重新发布基线。客户端按完整公开身份关联解锁、历史与网格，物品搜索可用 `$` 加变体短码缩小范围；从目录移除的已获变体在介绍页保留历史计数。选中表历史只取请求者的日志，摘要和变更按同一修订顺序提交。正文与恢复规则见[网络与同步](../foundation/network.md)。

客户端由 `JournalClientConnection` 管理连接代次、已提交的日志摘要和选中表历史，`ArchaeologyJournalClientState` 对 UI 暴露目录、进度与通知回调（详见[客户端与 GUI](client-ui.md)）。

## 9. 扩展点：新增追踪来源

- **直接包裹生成逻辑**：定义 `LootCapture.Source`，在生成调用外层使用 `LootCapture.capture(source, target, generator)`，或对已生成掉落调用 `submitFinal`；需要跨越不同 Mixin 钩子生命周期时持有 `CaptureHandle` 并在结束时完成提交或中止。
- **选择结算目标**：钓鱼、淘洗、陶罐与化石猎手等即时落入玩家行为使用 `LootSettlementTarget.IMMEDIATE`；可疑方块与战利品容器等可能不取走物品的场景使用 `Deferred(PendingTarget)`。
- **扩展回调订阅**：优先融入固定命名结算步骤；遗留的 `LootTrackingEvents.register(priority, listener)` 兼容语义见[战利品追踪核心数据流](../internals/journal-tracking.md)。

## 10. 约束与陷阱

- **目录整代原子发布**：新增全代派生数据必须放入 `CatalogGeneration` 的静态部分同步构建，禁止在多字段上分步赋值。
- **区分目录候选与运行时发现**。完成度、一次性完成奖励与介绍页分母使用 `CatalogGeneration.completionItems()` 汇总目录声明的 `STATIC` 和 `MOD_INTEGRATION` 签名。`UNKNOWN_RUNTIME` 可展示、解锁和写入进度。管理解锁读取 `displayTables()`。[目录诊断](../internals/journal-catalog-build.md#3-调试命令与目录稳定性)
- **状态反序列化只读当前字段**：所有旧存档兼容转换必须注册到 `JournalNbtMigrator`，不得在状态类的 `readFrom` / `fromTag` 编写回退分支。
- **迁移必须连续且拒绝降级**：遇到高于当前版本的数据立即拒绝；非幂等布局迁移必须使用 `ABORT_IF_INTERRUPTED`。
- **延迟写盘是有意性能取舍**：普通日志写入每 200 tick 批量落盘（崩溃可能损失约 10 秒最近普通变更），禁止改为每次记录同步刷盘。
- **最近遇到表跳过实体/方块默认掉落**：`RecentLootTableService` 不记录 `entities/` 与 `blocks/` 表，也不创建会话。
- **显式删除日志不回退累计进度**：GUI 删除日志仅删条目，不回退生命周期计数、表解锁、物品计数、完成奖励与成就。
- **实体容器追踪状态在销毁时终结**：状态保存于实体 NBT 中，区块卸载时不可提前清空。

## 11. 相关文档

- [考古日志存储与迁移](../internals/journal-log-storage.md)
- [战利品追踪核心数据流](../internals/journal-tracking.md)
- [笔记目录构建细节](../internals/journal-catalog-build.md)
- [战利品表系统](loottable.md)
- [网络与同步](../foundation/network.md)
- [Mixin 边界与接线](../foundation/mixin.md)
- [客户端与 GUI](client-ui.md)
- [配置与第三方联动](../foundation/config-and-integrations.md)
- [进度（成就）系统](advancement.md)
- [笔记分类格式](../../api/journal-categories.md)
