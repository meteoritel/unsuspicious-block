# UI kit 公开 API 与兼容策略

本模组的自有 GUI 消费独立库 **Meteo's UI Kit** 的公开包 `com.meteorite.meteosuikit.api`。**职责划分**：宿主持有业务投影、权限校验、网络通信、配置落盘、阅读状态与贴图资源；UI Kit 负责通用输入路由、焦点管理、基础控件、排版裁剪、主题系统与底层绘制。

## 1. 公开入口包清单

完整方法签名以当前固定依赖版本的 sources JAR、Javadoc 及 UI Kit 仓库的 `docs/integration.md` 为准，宿主文档不镜像复制库实现或接口列表。

| API 包 | 宿主消费场景 |
|---|---|
| `control` | `UiScreen` / `UiThemedScreen`、组合根 `UiScreenBridge`、单多行文本编辑、列表、表单正文与滚动视图/容器、分页状态、控件组、文档阅读控件、模态框与灯箱 |
| `input` | 成员树 `UiChildren`、输入作用域 `UiInputScope`、唯一路由器 `UiInputRouter`、低层输入回退桥 `UiInputBridge`、页面回退、焦点与持续交互 |
| `layout` / `geometry` | 排版文档 `UiDocument` 及其目标快照、行/网格几何计算、坐标变换与矩形 |
| `style` | 主题上下文、语义文字配色（`UiTextScheme`）、控件与滑块外观、宿主皮肤与表面样式 |
| `number` | 精确数值输入框、合法数值域与滑条（如幸运值参数草稿） |
| `render` / `text` | 贴图切片与物品图标层、局部模型深度层、文本换行/省略裁剪与 Tooltip 辅助 |

`internal` 包属于库内部实现。宿主禁止直接导入、使用全限定名访问或恢复仓内旧 UI Kit 源码副本。

## 2. 版本与兼容策略

三端使用 [`gradle.properties`](../../../gradle.properties) 中 `meteos_ui_kit_version` 锁定的同一精确版本。Alpha 从本机专用仓库解析，候选版与正式版默认从远程 Maven 解析。[仓库选择与各平台依赖坐标](../foundation/architecture.md#45-meteos-ui-kit-依赖环境)

Fabric 元数据采用精确版本字符串。NeoForge 元数据与 Jar-in-Jar 使用 `[版本]`，Jar-in-Jar 同时配置 `prefer`。`checkUiKitPackaging` 核对两端归档内嵌的库与元数据版本。

## 3. 接入规范

### 3.1 普通页面与考古笔记

- **继承与生命周期**：独立界面继承 `UiThemedScreen`，考古笔记继承 `UiScreen`。控件实例与 `UiInputScope` 由页面稳定持有；准备阶段同步业务投影，布局阶段刷新几何，绘制阶段读取同一命中快照。
- **主题注入**：主题化根页面传入 `Supplier<? extends UiStyleSource>`（动态上下文使用 `context::current`，固定主题传入固定供应商），主题发布版本号变化时自动刷新控件排版与缓存，并保持现有焦点和编辑草稿。
- **主题委托与文字色**。`UnsuspiciousUiTheme` 实现 `UiStyles.Forwarding`，由 `delegate()` 提供承载皮肤、尺寸与配色的 `UiStyleSource`。自绘文字通过当前样式源的 `textScheme()` 读取通用语义色。笔记 Tooltip 保留羊皮纸主题的外框，文字颜色使用 `UiTextScheme.DARK`。
- **语义状态入口**：普通页面直接使用 `UiStatefulWidget` 的 bounds、可见性、可用性和布局身份操作。具体控件同步原版模型并在隐藏/禁用时结清子会话；配置行通过 editor 的 `setEnabled` 应用权限。自定义控件私有组合 `UiWidgetShell`，包装器与核心共享真实焦点和状态。
- **主题覆盖**：换根主题保留显式结构、完整 skin 与文字覆盖；组 `setStyle` / `clearStyleOverride` 广播到当前成员并更新后续默认值，组 `style()` 查询后续成员默认。单控件清结构与清完整 skin 使用各自明确入口。
- **控件与输入**：`UiControl` 显式启用可聚焦能力并在“配对释放且仍命中”时执行动作；`UiControlGroup` 按稳定业务键复用列表项；`UiTextInput` / `UiTextArea` 自身持有草稿、选区与局部撤销，提交前由宿主执行业务校验。
- **固定与动态操作**。`UiControls` 根据主题、角色与矩形创建可聚焦的文字按钮、图标按钮或热点。页面持有固定控件并注册到实际 `UiChildren`，动态操作由 `UiControlGroup` 按枚举或资源标识等稳定业务键复用。`UiControls.configureIcon` 更新既有控件的图标、提示与动作，宿主提供文案和业务回调。
- **身份与层序**。`UiControlGroup` 按稳定键复用控件，存活控件按首次创建顺序绘制。动态组在 `endUpdate()` 后通过 `inputChildren().setTabOrder` 单独指定导航顺序。笔记行组由 `JournalControls.finishRows` 按从上到下、从左到右排列，网格按格子依次访问主动作和角标。成员移除后重新加入会创建新实例，宿主同步更新所持引用。
- **布局组合**：不同用途的操作分别组成布局列表，几何分配与控件摆放共用同一列表顺序。`UiLinearLayout` 提供有界横纵几何，`UiFlowLayout` 提供按宽度换行几何；宿主负责将结果应用到实际控件，并按业务需求选择布局。
- **单行呈现**：`UiTextInput` 保留原版编辑模型，私有视图统一无阴影正文、占位文字、光标、选区与鼠标寻址；颜色读取当前主题，水平窗口随编辑、resize 和语言资源更新。搜索及数值字段直接消费同一控件。
- **笔记视口与工具**：宿主声明最小逻辑画布，`UiScreen.viewport()` 根据实际 framebuffer 与原版 GUI 倍率选择整数物理像素倍率，统一 GUI 与书页逻辑坐标的正逆换算；绘制、鼠标位置和拖动增量共用同一比例。绘制回调保留 `double` 逻辑指针，传给原版整数接口时再取整。像素不足 `1×` 时连续缩小以保留访问能力。`UnsuspiciousUiTheme.PARCHMENT` 通过 `UiThemes.builder()` 与 `UiSkinImages` + `UiNineSlice` 注入图集按钮皮肤，`UiAtlas` 托管统一 `ui_atlas.png` 精灵切片，`JournalControls` 组装图标、侧签/书签与翻页皮肤，点击与持续交互由 UI Kit 接管。
- **Tooltip 与裁剪**。绘制期间布局与焦点稳定的页面将同层同帧的 `UiPointer` 交给 `UiTooltipPresenter.renderResolved`。绘制时会更新字段或画布位置的表单和灯箱在绘制后调用 `renderActive` 重新解析。两条路径都遵守 `allowsTooltip()`，按当前作用域的提示层在原版 GUI 空间绘制。自绘裁剪通过 `UiRenderLayers.enableScissor/disableScissor` 在 `finally` 中配对，提示在裁剪恢复后绘制。
- **分页、滚动与表单**。分页复用 `UiPaginationState`。目录通过 `UiScrollContainer` 和 `UiGridMetrics` 处理滚动视口内的实际行格。配置、日志保留和管理详情使用 `UiFormBody` 装配字段、标签、动作与自绘说明，焦点监听器调用 `reveal(current)`。普通行整体滚入，配置页复合行用 `UiFormBody.Reveal.FOCUSED_CONTROL` 按键盘焦点子控件的真实边界滚入，鼠标点击保持滚动位置。配置页页脚、管理页搜索行及场景确认动作通过 `UiWidgetRow` 登记真实控件。内容、自然高度或字体资源改变后调用 `invalidateLayout()`。
- **阻尼与成员帧**：`UiScrollView` 唯一持有实际偏移与阻尼目标。滚轮累积目标，恢复位置及焦点滚入立即定位，键盘平滑导航调用 `ensureVisibleSmoothly`。`UiScreen` 在准备、布局和选域后推进活动内容的 `advanceFrame(long)`，再解析命中与绘制；容器沿实际成员树转发，私有持有滚动视图的包装器转发帧和退出通知。表单推进后更新真实字段坐标，隐藏、禁用或切域结清旧目标。目录只提供内容和条目索引快照。

### 3.2 模态框与持续交互

- 二次确认使用 `UiModalStack`。根屏幕通过 `UiScreen.installModalStack` 将栈接入输入路由，栈顶变化时刷新活动作用域。有确认框时使用栈顶的 `UiInputScope`，栈为空时使用页面提供的作用域。笔记由 `JournalOverlays` 管理 `UiOverlay` 与 `UiLightbox` 的层切换和业务清理，路由器负责遮罩拦截、焦点归还与迟到事件阻断。
- 页面通过活动 scope 的 `setNavigationBack` 注入返回动作，kit 处理第四个鼠标键及内容未消费的 Backspace；文本局部撤销保持独立。回退前取消持续交互，侧键的配对释放只消费，不重复导航。输入回调卸载 `UiScreen` 后，事件结束刷新保持旧根关闭。
- 拖动、长按与框选等持续操作通过所属作用域的 `UiInteractionSession` 绑定实际交互目标，在目标隐藏、禁用、切域或销毁时自动结清，禁止在控件内部自建第二套全局指针捕获。

### 3.3 文档阅读与业务呈现

场景摘要按钮使用 `UiLabelPresentation.Overflow.ELLIPSIS` 在控件文字带内按样式省略。提示、无障碍名称与快照使用完整摘要。

场景页由 `ScenarioPageBuilder` 构造逻辑 `UiNode` 与业务动作，`ScenarioDetailPanel` 组合 `UiDocumentView`，通过背景回调识别 Heading payload 并绘制分区贴图。宿主绘制外边框并保存滚动位置，UI Kit 负责折行、滚动条、动作导航、裁剪与鼠标和键盘的配对激活。

`ScenarioExpandedOverlay` 在同一灯箱内切换条件工作台与物品详情，两者共用 `LightboxBoardContent`。场景灯箱通过 `UiLightbox.Options.builder()` 和 `apply` 注入羊皮纸主题、九宫格底板、工具栏图标与提示，禁用点击遮罩关闭并显示平移锁定按钮。陶轮预览在构造灯箱时传入 `Options`，配置暗色主题、图标和关闭策略。灯箱将平移锁定状态同步给内容。锁定时，拖动会取消内容按压并保持平移位置。场景与陶轮共用 `LightboxLabels` 的默认文案，场景单独提供适配与平移提示。

灯箱视口 `FRAME` 转发 `UiLayoutSource` 内容并叠加视口裁剪。画布按逆绘制顺序命中，可操作热点用 `lightbox/<id>` 与稳定的 `BoardTarget` 标识。空白区和滚动条只归属画布，纯展示热点和文档行的 `target` 为空。

`UiDocument` 默认单行悬停滚动，reader 显式使用带样式折行。视觉续行共用逻辑父行和动作身份，leading/trailing 图标只出现一次；命中使用实际片段，Frame 使用自身裁剪和变换。`UiDocument.targets()` 提供实际叶子文档、出现路径、payload 与内容/屏幕矩形；`contentClip()` 给出祖先 Frame 裁剪，根外层由 reader 裁剪。出现路径服务当前内容树，跨内容版本的业务身份放入 payload。

文档内容版本、宽度、字体或语言失效触发重排，滚动复用布局。按压期间内容或排版变化会取消旧目标。语言变化由宿主调用布局失效入口，资源重载通过灯箱的资源失效回调处理。

自绘单行文本使用 `TextScroll.drawWithEllipsis`，超宽时默认省略，悬停时在可用宽度内往返滚动。目录、网格与日志面板持有 `UiTextMetrics`，缓存文本测宽和省略结果。使用已测宽度的绘制入口时，宽度取自同一字体与语言下的度量。

笔记的 `JournalTooltipBuilder` 组装 `UiRichTooltipSpec`，`JournalRichTooltip` 把 `UiRichTooltip.presentation` 绑定到命中，并提供模组图像解析器与默认溢出文案。`UiRichTooltip` 根据主题、可用宽度与高度排版，在高度不足时尝试加宽重排，再按预算截断。[文本格式规范](../foundation/text-format.md#8-gui-内文本规范)

### 3.4 容器屏幕与只读呈现

- **`PotteryWheelScreen`**：保留原版 `AbstractContainerScreen`、Menu 与 Slot；模式按钮、预览交互和灯箱由唯一 router 与 `UiScreenBridge` 接入。bridge 使用原生 GUI 恒等视口，共同执行准备、布局、选域与帧推进；事件未被 kit 消费或阻断时回退父类。提示直接用 `UiTooltipPresenter` 的默认层，无命中（null 或 EMPTY 的 owners 为空）才回退原版槽位提示，真实 kit 命中保留遮挡关系。预览投影为 `UiIcon.Item` 或 `UiIcon.Rendered`，页面和 `UiIconLightboxContent` 共用同一投影规则；有效左键配对、输出未变、未拖动且释放仍在预览内时打开灯箱。输出变化、隐藏、resize 或切域结清旧按压，拖动保持旋转。灯箱通过 `UiScreenBridge.attach(this)` 在平台前置事件中接收鼠标，并暂停底层槽位悬停。JEI 的并排界面与进度箭头配方热区跟随灯箱状态，关闭后随容器作用域恢复。文字通过本地化 Labels 提供。资源失效钩子刷新模式文案与灯箱标题/布局，图标绘制读取当前游戏资源并保留灯箱缩放和平移。
- **`SpecimenBoxScreen`**：无自有交互控件，仅用 UI Kit 图标与文本能力绘制表面，槽位交互完全交由容器父类。
- **进度与客户端动作**。目录、介绍页与日志详情分别持有 `UiProgressBar`，共享 `JournalPalette` 的样式。宿主提供进度比例、完成状态和单调毫秒时间，控件负责确定性静态填充、平滑过渡与可选标签。坐标按钮使用 `UiActions` 写入剪贴板、播放点击音效并显示动作栏反馈，笔记外链确认复用剪贴板动作。
- **Toast 半透明九宫格**。`ToastFrame` 使用 `UiNineSlice.renderBlended` 绘制外框与插槽底板。该入口在启用默认混合前提交已有批次，绘制后提交该九宫格并关闭混合。
- **HUD、Toast 与局部模型层**：HUD、Toast、富 Tooltip 与 JEI 自有界面保持各自原有生命周期，按需调用 UI Kit 绘制表面、文本或图标；3D 物品与模型在 `UiRenderLayers.item` / `model` 局部深度上下文内渲染，装饰层与主图标处于同一局部层，数量角标绘制在前景层，模型共享 GPU 工作区由 UI Kit 的客户端资源世代与终止事件统一释放，关屏只清理宿主业务资源。

## 4. 边界检查与构建校验

### 4.1 布局与帧采集

根完成准备、布局与选域后 `hasCommittedLayout()` 返回真。`activeInputScope()` 统一给出模态栈顶或当前页面作用域。`inspectPointerHit(guiX, guiY)` 从原版 GUI 坐标查询当前命中，准备前、调整尺寸后尚未重新提交或关屏后返回空命中。自定义 `hitTest` 可以刷新局部几何投影，读取路径应避免提交搜索或消费导航。

`UiScreen.layoutNodes()` 从活动树提供原版 GUI 坐标的快照，包含稳定 key、原始矩形和有效裁剪。`UiOverlay` 转发当前内容的布局。管理树与语言列表用实际列表作为行 target，以 `TreeRow.key()` 或语言码标识行。未解锁条目遵守隐藏规则。实际绘制后读取快照，点击前用 `isLayoutTarget` 核对归属链。

`UiLayoutNode.textBudget` 表示扣除边距和图标占位后的文字带宽。`UNMEASURED` 表示未测量，零表示无剩余空间。裁剪判断直接读取 `clipped()`，该值在逻辑空间计算，随缩放投影保留。

`UiFrameCapture.capture(Path)` 接收客户端主线程请求，在后续完成帧采集并异步写入原尺寸 PNG。请求绑定当前世界、Screen 与窗口尺寸；采样前上下文变化、重复请求、目标已存在或停止会明确结清。库拥有帧生命周期与图像资源，AutoJS 调度、业务 readiness、断言和报告归[核心探针](../../../tools/probes/README.md)。

### 4.2 门禁

1. **静态边界检查**：运行 `python tools/checks/check-ui-kit-boundaries.py`，核验：① 无仓内旧 kit 目录或残留包引用；② 仅消费 UI Kit `api` 包（禁止引用 `internal`）；③ UI Kit 仅由 `client` 所有者引用；④ `common` 无 Loader 导入。
2. **构建与打包检查**：按[开发流程](../../guides/development.md)检查工作区报错后按[仓库选择](../foundation/architecture.md#45-meteos-ui-kit-依赖环境)串行构建，并通过 `checkUiKitPackaging` 核对双端产出 JAR 中内嵌库与元数据的精确一致性（确认未误展开库 class 或混入开发样例）。

## 5. 相关文档

- [笔记 GUI 内部机制](journal-ui-internals.md)
- [客户端与 GUI](../subsystems/client-ui.md)
- [架构总览](../foundation/architecture.md)
- [配置与第三方联动](../foundation/config-and-integrations.md)
- [仓库工具](../../../tools/README.md)
