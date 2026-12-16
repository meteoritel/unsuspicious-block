"""选择用例并按启动需求组织隔离会话。"""
from collections.abc import Callable
from dataclasses import dataclass, replace

from . import cases, command_cases, journal_cases, loot_ui_cases, recipe_cards, wiki_journal, wiki_scenes, world_cases
from .runtime import LaunchNeeds, WITH_CLIENT
from .scenes import ARENA_FIXTURES
from .verdicts import Check


PACK = 'pack.mcmeta'
SCAN = 'data/usb_probe/loot_table/archaeology/scan.json'
SCAN_ENTRY = 'data/usb_probe/unsuspiciousblock/loot_invocation_entries/scan.json'
LUCK_SIM = 'data/usb_probe/loot_table/archaeology/luck_sim.json'
LUCK_SIM_ENTRY = 'data/usb_probe/unsuspiciousblock/loot_invocation_entries/luck_sim.json'
UI_EVOLUTION = 'data/usb_probe/loot_table/archaeology/ui_evolution.json'
UI_EVOLUTION_ENTRY = 'data/usb_probe/unsuspiciousblock/loot_invocation_entries/ui_evolution.json'
COMPLETE = 'data/usb_probe/loot_table/archaeology/complete.json'
RIVER = 'data/unsuspiciousblock/loot_table/gameplay/panning/river.json'
TRADES = 'data/usb_probe/merchant_cat_trades/architecture.json'
SCAN_FIXTURES = (*ARENA_FIXTURES, 'data/usb_probe/function/arena/scan.mcfunction')
CATALOG_FIXTURES = (
    *SCAN_FIXTURES,
    SCAN,
    SCAN_ENTRY,
    'data/usb_probe/loot_table/archaeology/loading_parent.json',
    'data/usb_probe/loot_table/loading_child.json',
)
LOOT_UI_FIXTURES = (
    *ARENA_FIXTURES,
    'data/usb_probe/function/arena/loot_ui_matrix.mcfunction',
    'data/usb_probe/loot_table/archaeology/natural_parent.json',
    'data/usb_probe/unsuspiciousblock/loot_invocation_entries/natural_parent.json',
    'data/usb_probe/tags/item/debug_matrix_gems.json',
    'data/usb_probe/loot_table/debug/matrix_child.json',
    'data/usb_probe/loot_table/debug/glm_bonus.json',
    'data/usb_probe/loot_table/archaeology/debug/matrix_cycle_a.json',
    'data/usb_probe/loot_table/archaeology/debug/matrix_cycle_b.json',
    'data/usb_probe/loot_table/archaeology/debug/ui_matrix.json',
    'data/usb_probe/loot_table/archaeology/debug/ui_glm_matrix.json',
    'data/usb_probe/loot_table/archaeology/debug/ui_glm_sampled.json',
    'data/usb_probe/loot_table/archaeology/debug/ui_glm_world.json',
    'data/usb_probe/loot_table/archaeology/debug/ui_tool_matrix.json',
    'data/neoforge/loot_modifiers/global_loot_modifiers.json',
    'data/usb_probe/loot_modifiers/debug_ui_direct.json',
    'data/usb_probe/loot_modifiers/debug_ui_filter.json',
    'data/usb_probe/loot_modifiers/debug_ui_piece.json',
    'data/usb_probe/loot_modifiers/debug_ui_unknown_append.json',
    'data/usb_probe/loot_modifiers/debug_ui_world_replace.json',
    'data/usb_probe/unsuspiciousblock/loot_invocation_entries/debug_ui_matrix.json',
    'data/usb_probe/unsuspiciousblock/loot_invocation_entries/debug_ui_glm_matrix.json',
    'data/usb_probe/unsuspiciousblock/loot_invocation_entries/debug_ui_glm_sampled.json',
    'data/usb_probe/unsuspiciousblock/loot_invocation_entries/debug_ui_glm_world.json',
    'data/usb_probe/unsuspiciousblock/loot_invocation_entries/debug_ui_tool_matrix.json',
    'data/usb_probe/unsuspiciousblock/loot_invocation_entries/debug_matrix_cycle_a.json',
)


@dataclass(frozen=True)
class ProbeSpec:
    execute: Callable[[cases.Case], None]
    surface: str
    purpose: str
    required: tuple[Check, ...]
    needs: LaunchNeeds = LaunchNeeds()
    evidence: tuple[str, ...] = ()
    manual: bool = False
    asset: bool = False


CASES = {
    'runtime-artifact': ProbeSpec(cases.runtime_artifact, 'server', '发布物与 Loader 身份',
                                  (Check('artifact-digest', '指定宿主发布物摘要', '服务端 Loader 加载路径的文件'),)),
    'scan-take-journal': ProbeSpec(journal_cases.scan_take_journal, 'gui', '扫描、取物、日志与镜像',
                                   (Check('scan-loot', '扫描夹具的固定种子与掉落', '服务端结算日志'),
                                    Check('scan-active-detail', '本次取物新增日志身份', '客户端活动详情')),
                                   LaunchNeeds(WITH_CLIENT, (*SCAN_FIXTURES, SCAN, SCAN_ENTRY))),
    'journal-viewport': ProbeSpec(journal_cases.journal_viewport, 'gui', '窗口倍率、详情保持与输入命中',
                                  (Check('viewport-modal-resize', '缩放重新摆放当前确认框', '客户端活动输入布局'),
                                   Check('viewport-active-detail', '调整窗口前选定的日志身份', '客户端活动详情')),
                                  LaunchNeeds(WITH_CLIENT, (*SCAN_FIXTURES, SCAN, SCAN_ENTRY))),
    'ui-member-tree': ProbeSpec(journal_cases.ui_member_tree, 'gui', '焦点、模态和活动输入树',
                                (Check('member-log-detail', '本次真实点击的日志身份', '客户端活动详情'),),
                                LaunchNeeds(WITH_CLIENT, (*SCAN_FIXTURES, SCAN, SCAN_ENTRY))),
    'cat-carried-binding': ProbeSpec(world_cases.cat_carried_binding, 'server', '携带扫描的绑定与写回',
                                      (Check('bound-carrier-owner', '已登录玩家的 UUID', '标本箱内信物绑定所有者'),),
                                      LaunchNeeds(WITH_CLIENT)),
    'cat-player-journey': ProbeSpec(world_cases.cat_player_journey, 'server', '真实喂食、羁绊及同步',
                                     (Check('feed-cooldown', '冷却内只累计首次喂食', '真实交互后的服务端羁绊'),),
                                     LaunchNeeds(WITH_CLIENT, ARENA_FIXTURES)),
    'panning-settlement': ProbeSpec(world_cases.panning_settlement, 'server', '长按淘洗及中断结算',
                                     (Check('panning-loot', '固定河流夹具掉落两个金粒', '服务端结算日志'),
                                      Check('panning-clock', '服务端接受的手、介质和时钟', '客户端淘洗快照'),
                                      Check('panning-target-lock', '切换命中目标并保持两点和工具状态', '服务端会话与结算'),
                                      Check('panning-tap', '短促右键触发起手后结束，不扣次数或耐久', '服务端会话与结算'),
                                      Check('panning-look-away', '移开视线中断长按，不扣次数或耐久', '服务端会话与结算'),
                                      Check('panning-unsupported-variant', '铜盘无法淘洗熔岩变体，状态保持不变', '服务端会话与结算')),
                                     LaunchNeeds(WITH_CLIENT, (*ARENA_FIXTURES, RIVER,
                                                               'data/usb_probe/function/arena/panning.mcfunction'),
                                                 own_world=True, own_world_reason='覆盖模组内置河流战利品表并验证首次发现日志')),
    'panning-generation': ProbeSpec(world_cases.panning_generation, 'server', '跨区块采样和特殊淘洗点奖励',
                                     (Check('panning-chunk-seam', '接缝夹具的有效河流水面 X=15', '真实落点采样'),
                                      Check('panning-special-reward', '冷却中只在最近未占用水面生成一次特殊点',
                                            '真实生成与维度账本'),
                                      Check('panning-ledger-expiry', '卸载登记项到期释放锚点并保留标记', '维度账本')),
                                     LaunchNeeds(fixtures=('data/usb_probe/function/arena/panning_generation.mcfunction',),
                                                 own_world=True, own_world_reason='修改世界维度淘洗账本并写入区块接缝结构')),
    'journal-restart': ProbeSpec(journal_cases.journal_restart, 'gui', '重启与空客户端缓存恢复',
                                  (Check('restored-server', '重启前核对过的权威快照', '重启后的服务端存档'),
                                   Check('restored-client', '重启前核对过的权威快照', '空缓存客户端的同步状态')),
                                  LaunchNeeds(WITH_CLIENT, (*SCAN_FIXTURES, COMPLETE),
                                              own_world=True, own_world_reason='验证服务端停服重启及空缓存客户端重连恢复')),
    'simulation-reload': ProbeSpec(journal_cases.simulation_reload, 'gui', '场景提交与目录重载',
                                    (Check('simulation-after-reload', '重载前 luck=0/2 模拟与 reload 后新代次 luck=1 输入',
                                           '客户端重载后场景状态与概率结果'),),
                                    LaunchNeeds(WITH_CLIENT, (*SCAN_FIXTURES, SCAN, SCAN_ENTRY, LUCK_SIM, LUCK_SIM_ENTRY))),
    'journal-catalog-loading': ProbeSpec(journal_cases.journal_catalog_loading, 'gui', '静态目录、概率与阅读位置',
                                         (Check('static-server', '固定根表、子表及分类夹具', '服务端发布目录'),
                                          Check('static-client', '固定根表、子表及分类夹具', '客户端同步目录'),
                                          Check('measured-current', '基准结果与重建代次匹配', '客户端结果与服务端展示状态'),
                                          Check('individual-reading', '选中的具体日志详情', '单表回填后的客户端活动详情'),
                                          Check('shared-reading', '选中的具体日志详情', '基准队列排空后的客户端活动详情')),
                                         LaunchNeeds(WITH_CLIENT, CATALOG_FIXTURES)),
    'journal-wire-cache': ProbeSpec(journal_cases.journal_wire_cache, 'gui', '目录传输分片、压缩编码与坏块重传恢复',
                                    (Check('wire-catalog-index', '服务端索引摘要与客户端目录公告及传输完整性匹配', '双端索引摘要与 [usb-journal-wire] 日志'),
                                     Check('wire-fragment-integrity', '压力表详情与调用说明的多片连续偏移及压缩编码', '客户端 [usb-journal-wire] 日志'),
                                     Check('disk-cache-corruption-recovery', '损坏磁盘缓存分片后客户端丢弃并从网络恢复同摘要分片', '客户端磁盘缓存文件与网络重传日志')),
                                    LaunchNeeds(WITH_CLIENT, CATALOG_FIXTURES, own_world=True, loot_profile=True,
                                                own_world_reason='写入大表压力夹具并破坏客户端磁盘分片以验证网络重传')),
    'core-architecture-inventory': ProbeSpec(cases.core_architecture_inventory, 'server', '交付、采掘及到期规则',
                                              (Check('specimen-box-mainhand', '主手右键使用标本箱后触发图腾与快捷取物', '服务端容器及玩家背包'),
                                               Check('specimen-box-offhand', '副手右键使用标本箱后触发图腾与快捷取物', '服务端容器及玩家背包'),
                                               Check('smithing-delivery-modes', '锻造配方多模式取出结果与材料消耗', '锻造菜单与玩家背包'),
                                               Check('full-inventory-smithing', '满背包时保留锻造输入', '锻造菜单结算后的库存'),
                                               Check('natural-bone-mining', '普通与附魔镐采掘自然骨块的掉落及标记清除', '维度骨块追踪与掉落实体'),
                                               Check('pottery-wheel-settlement', '陶轮预览产出与消耗返还状态', '陶轮方块实体'),
                                               Check('merchant-unload-expiry', '卸载商猫占位并在到期后释放', '维度商猫出生数据')),
                                              LaunchNeeds(WITH_CLIENT, ARENA_FIXTURES,
                                                          own_world=True, own_world_reason='修改维度商猫状态并验证主副手交付')),
    'core-architecture-catalog': ProbeSpec(cases.core_architecture_catalog, 'server', '目录、组合条目与引用投影',
                                            (Check('ordered-loot', '组合条目、零权重、内联引用夹具', '实际掉落与目录投影'),),
                                            LaunchNeeds(fixtures=(PACK,),
                                                        own_world=True, own_world_reason='动态改写数据包与损坏分类文件触发目录失败与恢复')),
    'merchant-trade-pool': ProbeSpec(cases.merchant_trade_pool, 'server', '商人交易权重与无效条目',
                                     (Check('merchant-valid-offers', '固定种子和交易夹具', '真实商人报价'),),
                                     LaunchNeeds(fixtures=(TRADES,))),
    'core-architecture-storage': ProbeSpec(cases.core_architecture_storage, 'server', '旧档迁移与重启持久化',
                                            (Check('restored-deadlines', '第一次迁移核对的截止时间', '第二次重启读取的存档'),),
                                            LaunchNeeds(own_world=True, own_world_reason='写入旧版 .dat 存档并多次停服重启验证迁移')),
    'ui-form-bodies': ProbeSpec(journal_cases.ui_form_bodies, 'gui', '正文输入与保存',
                                (Check('retention-limit', '提交到界面的固定保留上限', '服务端保留配置'),),
                                LaunchNeeds(WITH_CLIENT, (*SCAN_FIXTURES, SCAN, SCAN_ENTRY))),
    'ui-evolution': ProbeSpec(journal_cases.ui_evolution, 'gui', '0.2.0 灯箱命中、只读查询、动态导航、复合滚入与省略提示',
                              (Check('lightbox-snapshot', '灯箱布局快照转发内容节点并叠加视口裁剪', '活动 Screen 布局节点'),
                               Check('lightbox-target-gate', '灯箱内重叠热点、滚动条、空白区与上层浮层遮挡的目标判定', 'Screen.isLayoutTarget 与只读命中'),
                               Check('readonly-no-side-effects', '只读命中、网格批量与 JEI 悬停读取不改动界面状态', '读取前后布局与控件状态'),
                               Check('dynamic-tab-order', '推荐浮层与场景栏动态按钮的 Tab/Shift+Tab 顺序与视觉顺序一致', '键盘焦点序列与控件几何'),
                               Check('compound-form-reveal', '复合表单键盘滚入子控件并保持页脚固定', 'UiFormBody 控件布局'),
                               Check('styled-ellipsis-tooltip', '场景摘要省略时保留完整文案与完整提示', '场景栏控件布局与富提示')),
                              LaunchNeeds(WITH_CLIENT, (*SCAN_FIXTURES, UI_EVOLUTION, UI_EVOLUTION_ENTRY))),
    'creative-tab': ProbeSpec(cases.creative_tab, 'gui', '创造模式物品栏标签与物品',
                              (Check('creative-tab-visible', '创造栏真实翻页可见本模组标签、名称、图标及物品', 'CreativeModeInventoryScreen 活动页签'),),
                              LaunchNeeds(WITH_CLIENT)),
    'recipe-card-export': ProbeSpec(recipe_cards.export_recipe_cards, 'gui', 'JEI 配方和 PNG 导出',
                                    (Check('exported-files', '选中配方的预期输出路径', '写入磁盘的 PNG 文件'),),
                                    LaunchNeeds(WITH_CLIENT, recipe_cards=True),
                                    evidence=('recipeCardManifest',), asset=True),
    'cat-bond-command': ProbeSpec(
        command_cases.cat_bond_command, 'server', '真实玩家羁绊命令的日志回显',
        (Check('bond-command-result', '真实玩家羁绊设置 17 后增加 5', '服务端控制台的函数存储读回'),),
        LaunchNeeds(fixtures=(command_cases.CAT_BOND_FUNCTION,), own_world=True,
                    own_world_reason='需真实玩家手动进服并独立采集命令日志', autojs=()),
        evidence=('commandLog',), manual=True),
    'wiki-workshop-screenshot': ProbeSpec(
        wiki_scenes.workshop_screenshot, 'gui', '猫之瞳铁砧、附魔台和砂轮截图',
        (Check('workshop-screens', '三个独立工作台的界面类型', 'UI Kit 的实际 Screen 回执'),),
        LaunchNeeds(WITH_CLIENT, wiki_scenes.WORKSHOP_FIXTURES, own_world=True,
                    own_world_reason='固定沙漠布景与纯净无干扰工作台截图场景', wiki_desert=True), asset=True),
    'wiki-reader-screenshot': ProbeSpec(
        wiki_scenes.scan_screenshot, 'gui', '可疑读取器范围扫描 HUD 截图',
        (Check('scan-targets', '场景中固定坐标、物品和数量', '客户端实际范围扫描结果'),),
        LaunchNeeds(WITH_CLIENT, wiki_scenes.SCAN_FIXTURES, own_world=True,
                    own_world_reason='固定沙漠布景与高视野干净扫描截图场景', wiki_desert=True), asset=True),
    'wiki-journal-screenshot': ProbeSpec(
        wiki_journal.journal_screenshot, 'gui', '考古笔记目录、网格、日志、场景和浮层截图',
        (Check('journal-screens', '考古笔记素材文件名', '实际保存的 PNG 和帧回执'),),
        LaunchNeeds(WITH_CLIENT, wiki_journal.FIXTURES, own_world=True,
                    own_world_reason='构建独立笔记解锁记录与双语截图素材'), asset=True),
    'loot-parsing-ui': ProbeSpec(
        loot_ui_cases.loot_parsing_ui, 'gui', '采集复合 Debug 表的原生掉落、笔记与重载前后状态',
        (Check('ui-text-and-layout-clean', '普通玩家界面无未翻译键、未替换占位符、内部枚举与技术 ID 泄漏', '网格富提示渲染度量'),
         Check('ui-target-cards-present', '代表目标卡片存在且活动格位均读到 Tooltip', '活动网格批量快照'),
         Check('ui-glm-contract', 'ui_glm_matrix 经真实箱与 GLM 开关完成计入、排除、恢复闭环', '客户端场景快照与苹果概率'),
         Check('natural-startup-presets', '启动后声明的原版自然环境预设键集与 ruined_portal 负例', '服务端自然环境预设快照'),
         Check('natural-preset-warnings', '启动与重载期间零自然预设告警', '服务端日志增量'),
         Check('natural-preset-binding', '自然预设仅绑定自身入口而非预览或嵌套表', '服务端自然环境预设快照'),
         Check('natural-preset-null-override', '显式 null 配置在重载后取消原版自然预设', '重载前后自然环境预设对比')),
        LaunchNeeds(WITH_CLIENT, LOOT_UI_FIXTURES, language='zh_cn', loot_debug=True, loot_fixture=True,
                    own_world=True, own_world_reason='启用调试与夹具模组、改写普通世界与动态注入变体声明',
                    normal_world=True, tracked_tables=tuple(loot_ui_cases.NATURAL_CHESTS.values())),
        evidence=('observations',)),
}

SUITES = {
    'core': ('runtime-artifact', 'scan-take-journal', 'journal-restart', 'panning-settlement', 'cat-player-journey'),
    'journal-catalog': ('journal-catalog-loading', 'simulation-reload'),
    'journal-ui': ('scan-take-journal', 'journal-viewport', 'ui-member-tree', 'ui-form-bodies', 'ui-evolution'),
    'all': tuple(name for name, spec in CASES.items() if not spec.asset and not spec.manual),
    'assets': tuple(name for name, spec in CASES.items() if spec.asset and not spec.manual),
}


def sessions(selected, languages=('en_us',)):
    """按 session_key 聚合非 own_world 的共享用例，消除相邻排列导致的重复 JVM 启动。"""
    grouped = {}
    order = []
    for name in selected:
        spec = CASES[name]
        needs = spec.needs
        key = ('own', name) if needs.own_world or spec.asset else ('shared', needs.session_key())
        if key not in grouped:
            grouped[key] = []
            order.append(key)
        grouped[key].append(name)

    plan = []
    for key in order:
        names = grouped[key]
        spec = CASES[names[0]]
        if spec.asset:
            plan.extend((replace(spec.needs, language=language), names) for language in languages)
        else:
            plan.append((spec.needs, names))
    return plan


def describe_cases():
    return [
        dict(id=name, purpose=spec.purpose, surface=spec.surface, manual=spec.manual, asset=spec.asset,
             evidence=spec.evidence,
             suites=[suite for suite, members in SUITES.items() if name in members],
             checks=[dict(id=check.id, basis=check.basis, source=check.source) for check in spec.required],
             **spec.needs.describe())
        for name, spec in CASES.items()
    ]