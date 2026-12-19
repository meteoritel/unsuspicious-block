# 网络与同步

本文档规定模组的双端网络边界、`ModPayloads` 通道声明与注册机制、通用同步模式及线路容量约束。各业务状态的所有权、具体触发时机与Payload 内部字段语义以对应子系统文档为准。

## 1. 声明与数据流

[`core.network.ModPayloads`](../../../common/src/main/java/com/meteorite/unsuspiciousblock/core/network/ModPayloads.java) 集中维护全部通道声明与协议版本（`PROTOCOL_VERSION`）：

| 声明清单 | 持有内容与消费方式 |
|---|---|
| `C2S_PAYLOADS` | 包含类型、Codec 与服务端处理器；服务端校验权限与参数合法性后转交业务服务 |
| `S2C_PAYLOADS` | 仅声明类型与 Codec；客户端接收处理由 `ClientPayloadBindings` 统一绑定 |

```mermaid
flowchart LR
    subgraph Common["common（共享与客户端隔离）"]
        MP["ModPayloads.S2C / C2S"]
        CB["ClientPayloadBindings（客户端状态绑定）"]
        CN["ClientNetwork（客户端发送入口）"]
        SN["Services.NETWORK（服务端发送 SPI）"]
    end
    subgraph Platform["Fabric / NeoForge 入口"]
        PR["公共入口遍历 C2S_PAYLOADS / S2C_PAYLOADS — 注册通道并绑定 C2S 处理器"]
        PC["客户端入口遍历 ClientPayloadBindings — 绑定 S2C 接收器并安装 ClientNetwork"]
    end
    MP --> PR
    MP --> CB
    CB --> PC
    PC -->|"接收经 JournalClientConnection 入队"| CB
    CN -->|"C2S 发送"| PR
    SN -->|"S2C 发送"| PC
```

- **通道唯一性校验**：初始化阶段检查同方向通道不重复；`ClientPayloadBindings` 校验绑定无重复且完整覆盖已声明的 `S2C` 条目，平台入口通过泛型捕获直接遍历绑定，无需查表强转。
- **公共声明隔离**：`ModPayloads` 仅依赖共享数据类型，不包含任何客户端类导入，保证专用服务端安全加载。

## 2. 端隔离与平台注册

| 平台入口 | 注册职责 |
|---|---|
| Fabric 公共入口 | 注册 C2S / S2C 类型与 Codec，并安装 C2S 接收器 |
| Fabric 客户端入口 | 遍历 `ClientPayloadBindings` 绑定 S2C 客户端接收器，并向 `ClientNetwork` 安装 `ClientPlayNetworking` |
| NeoForge 公共入口 | 注册 C2S；在专用服务端注册 S2C 类型与 Codec |
| NeoForge 客户端入口 | 遍历 `ClientPayloadBindings` 注册 S2C 类型、Codec 与客户端接收器，并安装 `PacketDistributor` |

NeoForge 握手阶段要求服务端具备客户端声明的必需通道；同一通道在一个物理端上只注册一次，两端统一使用 `ModPayloads.PROTOCOL_VERSION`。

淘洗会话通过 `panning_state` 向本人和观察者同步。Fabric 按接收方的频道能力发送，完整摇洗表现由支持该频道的客户端提供。[淘洗系统](../subsystems/panning.md)

**线程与连接代次约束**：
- Fabric C2S 接收后自动调度到服务器主线程；NeoForge 默认在主线程执行。
- S2C 回调保留原连接身份并交由 `JournalClientConnection` 在客户端 tick 内应用；断连或切服时推进连接代次（epoch），迟到的旧连接报文按归属直接丢弃。
- 源码端隔离检查规则见[仓库工具](../../../tools/README.md)。

## 3. 同步模式与线路契约

### 3.1 通用协议原则

- **协议版本与四层紧凑编解码**。目录与场景按四层契约传输：`CatalogIndexData`（首屏目录索引与轻量物品摘要）、`TableDetailData`（单表规范化共享池与获取路径）、`Descriptor`（共享条件池的调用说明）及 `ScenarioMeasurementDelta`（纯概率测量与运行时发现增量）。四层统一由 `CatalogStreamCodec`、`CatalogRuleCodec` 与 `JournalTextCodec` 以确定性紧凑格式编解码，普通物品显示名由客户端按注册表解析。展示文本只接受有界纯文本或单层翻译模板，参数限文本或无参本地名称。调用说明携带场景测值是否需要向服务端重新确认。线格式调整时同步更新读写两端、Fabric 受影响的版本化通道和 `ModPayloads.PROTOCOL_VERSION`。
- **正文上下文**：`JournalWireCompression` 统一读取规范正文、拒绝尾字节并释放缓冲区。NeoForge 对跨玩家共享的流式正文和本地缓存使用 `ConnectionType.OTHER`，符号表子缓冲区继承父级的注册表和连接类型。
- **目录快照一致性与内容寻址**：首屏目录索引与按表静态详情的 SHA-256 均计算于**未压缩规范字节流**，使摘要与压缩算法解耦；`CatalogGeneration.readSnapshot()` 与单表详情冻结缓存共用同一份压缩字节，客户端本地缓存按该摘要直接校验复用（构建细节见[笔记目录构建细节](../internals/journal-catalog-build.md)）。
- **按需概率计算的协议约束**（业务链路见[战利品表系统](../subsystems/loottable.md)）：
  - **共享选择值**。`ScenarioSelection` 携带当代签发调用、选中条件、排除来源、参数与环境口径。服务端按同一份签发域校验并规范化输入。模拟、缓存查询和辅助请求各自携带外层 `requestId`。
  - **打开调用**。调用请求可携带场景偏好。服务端在同一次受理中恢复场景并查找测量，必要时将其加入模拟队列。调用说明先于测量或拒绝发送，说明携带受理的输入键，后续沿同一票据交付。导航到子调用时可以单独获取沿途的调用说明。
  - **测值身份与交互身份分开**：结果按 `LootInvocationRef + inputKey` 校验并进入对应输入缓存；有效旧输入结果保留供切换查看，当前选择保持原值。只有种类和 `requestId` 匹配的回执能结束对应等待。Worker 按同代 `(调用地址, 规范输入)` 去重，每玩家等待关系保存最新票据，重试替换票据且只占一次额度；
  - **受理拒绝与缓存查询**。`ScenarioRequestRejectedPayload` 回显原票据与调用引用，并带当前代次和拒绝原因。匹配票据即可结束等待，过期回执仍匹配当前表身份时可以刷新目录。缓存查询返回命中、未命中、忙、过期或输入拒绝。被新票据替换、重复提交或交付时已失权的请求通过客户端超时或连接复位释放等待。
  - **单表回执**。场景测量通过 `unsuspiciousblock:sync_scenario_result_v22` 按票据单播。当步候选以未知原因标识。独立确认按群系和区域保留前缀、终点、数量与检查点区间。实机读数用 VarInt 依次传输确认命中、可能命中和有效抽数。类似物品的读数附带本场景是否观测到附魔的布尔值。客户端按本地语言生成说明。服务端按玩家可见调用过滤增量，在注册表上下文中预编码正文。同一提交中可见增量相同的订阅者共享字节数组。若同一请求票据已下发过 `PENDING` 预览且终态内容完全一致，服务端发送空正文回执，由客户端直接将同票据预览升格为 `COMPLETE`。线路 codec 只写标头和字节数组。客户端校验代次、票据与规范输入后解码正文并校验边界和尾部。
  - **推荐范围与见证**：辅助请求使用独立通道、冷却与请求序号，携带目标级 `ITEM / CHILD_TABLE` 或同内容版本的 `BRANCH` 引用。响应回显范围、候选选择、搜索终态及路径见证；客户端核对版本、基础输入、签发域与见证归属后提供应用预览，计算由玩家另行触发。求解边界见[战利品表机制](../internals/loottable-mechanics.md#32-条件组合模型与按需规划-simulationscenarioplanner)。

### 3.2 笔记事务

| 数据流 | 发布与提交 |
|---|---|
| 玩家日志 | 登录发布摘要。打开日志页请求选中表历史，按查询票据和修订提交。摘要、查询截点和后续变更共用一个队列；日常变更发布实际增删及统计。 |
| 玩家进度 | 登录和重置发布基线，普通变更发布脏表。客户端按已提交修订处理重复数据和间隙，界面刷新版本独立推进。 |
| 共享目录 | 目录公告包含代次、修订和跨代可复用的索引正文 SHA-256。客户端优先查询本地内容缓存，未命中再拉取压缩索引；单表详情按索引提供的每表 `detailHash` 依次检查内存、本地磁盘与服务端分片拉取。 |
| 单表详情与超大说明 | 单表静态详情与超出单包阈值的调用说明使用独立分片流，支持切表或关闭界面时经 `JournalTransferPayload.Cancel` 按票据取消，不阻塞目录索引、进度与日志流。 |

`JournalTargetCodec` 在引用处直接定义注册名和身份类型。精确变体用规范签名的 SHA-256 摘要，类似物品保留来源。`CatalogGeneration` 用完整身份检查摘要冲突；辅助请求按当代调用、可见表与规划候选反查。静态内容可按摘要复用，授权随调用票据重新核验。

`JournalPersonalCodec` 在 `journal_transfer_v26` 内分别编码进度表、日志摘要（含按来源 ID 聚合的正值 `sourceCounts` 映射）、所选历史与变更。玩家备注使用独立的有界纯文本字段。日志与进度携带各自的目标定义，完整解析且消费完正文后再交付客户端。存档 NBT 和精确组件数据留在服务端。

服务端按数据流推进连接发送队列。客户端完整组装后提交。缺片、超时和间隙触发一次自动恢复，容量或恢复失败进入界面可见状态。日志编辑回执匹配请求 ID、操作和表，已应用回执关联权威日志修订。Fabric 检查版本化通道能力，NeoForge 通过 `ModPayloads.PROTOCOL_VERSION` 协商。 [考古笔记系统](../subsystems/journal.md)

管理页打开时按需获取公共索引。服务端按资源代次、已发布目录和规则版本复用索引分片，个人最近记录只发给请求者。配置和表名批次组装完成后处理写入，分片失配按原请求号返回拒绝。客户端按票据配对预览数据和回执。配置保存进入等待应用，收到应用终态、期限到达或界面关闭后结束等待。断连或切世界清理连接作用域状态。目录容量失败以空帧告知客户端，具体超限来源见服务端日志。

### 3.3 线路预算

- **笔记下行压缩与分片**。目录索引、单表详情、超大调用说明、进度与日志共用 `JournalWireCompression` 封装（1 字节编码标记 + 4 字节原始长度；不超过 `8 KiB` 原样直写，超阈值使用流式 Deflate，解压前按事务配额硬上限校验防压缩炸弹）。每个分片封装上限为 `128 KiB`，头部空间由 `JournalTransferPayload` 预留，各 `Kind` 维持 64 MiB 解压上限。单人模式暂停期间冻结客户端传输超时时钟，恢复后沿已有偏移继续组装。
- **场景测量单包**。预编码正文共用 `JournalWireCompression`，解压预算为 1 MiB，最大线路正文包含压缩信封与压缩余量。票据 0 用于同场景实机观测更新。
- **批量删除**按 30 KiB 上行预算切分，同一请求的分片齐备后一次提交。缺片到期后释放批次并通知请求方。
- **管理数据**使用最高 128 KiB 的下行快照分片。规则草稿与名称编辑分片给上行自定义包头保留空间，名称分片按实际编码字节划分。
- **目录函数树裁剪**由 `CatalogStreamCodec` 定义。 [战利品表函数与展示规则](../internals/loottable-functions-and-display.md)

## 4. 扩展点：新增 Payload

1. 在 `core/network/payload/c2s/` 或 `core/network/payload/s2c/` 新建 Payload 类，定义 `TYPE` 与 `STREAM_CODEC`。
2. **C2S**：在 `ModPayloads.C2S_PAYLOADS` 注册条目（type + codec + handler），handler 内完成权限和参数校验后转交业务服务。
3. **S2C**：在 `ModPayloads.S2C_PAYLOADS` 声明 type 与 codec，同时在 `ClientPayloadBindings` 添加对应类型的客户端状态绑定；服务端序列化视图自动从同一声明派生。
4. **无需修改平台入口代码**：双端自动遍历上述清单完成注册。
5. 若传输战利品表目录对象，必须复用 `CatalogStreamCodec`；变更线上字段时同步更新 `ModPayloads.PROTOCOL_VERSION`。

## 5. 约束与陷阱

- **禁止在处理器中编写状态推拉循环**：Payload 处理器仅负责接收校验与事件转交，同步策略统一遵循第 3 节的三种模式。
- **严禁在 `common` 公共 S2C 声明中引用客户端类**：客户端处理逻辑必须隔离在 `ClientPayloadBindings` 中，由客户端入口装配。
- **个人展示状态禁止写入全服共享结构**：按需模拟结果、推荐预览等每玩家状态只能返回给请求者。

## 6. 相关文档

- [架构总览](architecture.md)
- [平台抽象](platform-spi.md)
- [考古笔记系统](../subsystems/journal.md)
- [战利品表系统](../subsystems/loottable.md)
- [客户端与 GUI](../subsystems/client-ui.md)
- [猫族关系系统](../subsystems/cat-favor.md)
- [附魔系统](../subsystems/enchantment.md)
