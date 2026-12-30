"""核对发布物、物品交互、目录和持久化。"""
from pathlib import Path
import json
import shutil

from .cases import catalog_generation
from .definition import LaunchNeeds, ScriptModule, WITH_CLIENT, probe
from .fixtures import CORE_CATALOG, CORE_INVENTORY, MERCHANT, fixture_files, write_graph_fixtures
from .execution import write_json
from .runtime import digest
from .scenes import ARENA_POSITION, move_player, stage_arena
from .screenshots import capture_frame
from .verdicts import Check, wait_for


CREATIVE_TAB_VISIBLE = Check('creative-tab-visible', '创造栏真实翻页可见本模组标签、名称、图标及物品', 'CreativeModeInventoryScreen 活动页签')


@probe(
    'creative-tab', purpose='创造模式物品栏标签与物品', order=6,
    surface='gui',
    required=(CREATIVE_TAB_VISIBLE,),
    needs=LaunchNeeds(WITH_CLIENT, modules=(ScriptModule('client', 'scripts/creative_tab.js'),)),
)
def creative_tab(case):
    case.client
    case.own_scene()
    case.action('server', 'Probe.command("gamemode creative UsbProbe")')
    case.expect('玩家进入创造模式', lambda: case.client.evaluate(
        'Probe.client().gameMode.hasInfiniteItems()'), bool, expected=True)
    case.action('client', 'Probe.closeScreen()')
    with case.step(CREATIVE_TAB_VISIBLE):
        case.action('client', 'Probe.openInventory()')
    case.expect('通过背包快捷键打开创造栏', lambda: case.client.evaluate('Probe.screenName()'),
                lambda name: name == 'net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen',
                expected='net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen')
    with case.step(CREATIVE_TAB_VISIBLE):
        pages = case.action('client', 'Probe.creativeTabPages()')
    case.record['creativeTabPages'] = pages['pages']
    found = pages['found']
    case.check(
        CREATIVE_TAB_VISIBLE,
        dict(
            presentOnPage=bool(found and 'unsuspiciousblock:main' in pages['pages'][-1]),
            visible=bool(found and found['visible']),
            title=found['title'] if found else None,
            icon=found['icon'] if found else None,
            hasJournal=bool(found and found['hasJournal']),
            nonEmpty=bool(found and found['itemCount'] > 0),
        ),
        dict(
            presentOnPage=True,
            visible=True,
            title='Unsuspicious Block',
            icon='unsuspiciousblock:archaeology_journal',
            hasJournal=True,
            nonEmpty=True,
        ),
        observation=found,
    )
    case.action('client', 'Probe.dismissNotifications()')
    path = case.runtime.directory / 'creative-tab.png'
    capture = capture_frame(case, path)
    capture['relative'] = path.name
    case.record['screenshots'].append(capture)
    case.equal('创造栏截图 Screen', capture['screen'], 'net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen')
    case.equal('截图世界', capture['dimension'], 'minecraft:overworld')


ARTIFACT_DIGEST = Check('artifact-digest', '指定宿主发布物摘要', '服务端 Loader 加载路径的文件')


@probe(
    'runtime-artifact', purpose='发布物与 Loader 身份', order=1,
    required=(ARTIFACT_DIGEST,),
    suites=('core',),
)
def runtime_artifact(case):
    runtime = case.runtime
    artifact = case.server.evaluate('Probe.artifact()')
    path = Path(artifact['path']).resolve(strict=True)
    expected = runtime.manifest['dependencies'][0]
    case.equal('发布 JAR 来源', str(path.parent), str(runtime.directory / 'server/mods'))
    case.check(ARTIFACT_DIGEST, digest(path), expected['sha256'], observation=artifact)
    case.equal('Minecraft 版本', artifact['minecraft'], runtime.launch['minecraft'])


SPECIMEN_BOX_MAINHAND = Check('specimen-box-mainhand', '主手右键使用标本箱后触发图腾与快捷取物', '服务端容器及玩家背包')
SPECIMEN_BOX_OFFHAND = Check('specimen-box-offhand', '副手右键使用标本箱后触发图腾与快捷取物', '服务端容器及玩家背包')
SMITHING_DELIVERY_MODES = Check('smithing-delivery-modes', '锻造配方多模式取出结果与材料消耗', '锻造菜单与玩家背包')
FULL_INVENTORY_SMITHING = Check('full-inventory-smithing', '满背包时保留锻造输入', '锻造菜单结算后的库存')
NATURAL_BONE_MINING = Check('natural-bone-mining', '普通与附魔镐采掘自然骨块的掉落及标记清除', '维度骨块追踪与掉落实体')
POTTERY_WHEEL_SETTLEMENT = Check('pottery-wheel-settlement', '陶轮预览产出与消耗返还状态', '陶轮方块实体')
MERCHANT_UNLOAD_EXPIRY = Check('merchant-unload-expiry', '卸载商猫占位并在到期后释放', '维度商猫出生数据')


@probe(
    'core-architecture-inventory', purpose='交付、采掘及到期规则', order=2,
    required=(
        SPECIMEN_BOX_MAINHAND,
        SPECIMEN_BOX_OFFHAND,
        SMITHING_DELIVERY_MODES,
        FULL_INVENTORY_SMITHING,
        NATURAL_BONE_MINING,
        POTTERY_WHEEL_SETTLEMENT,
        MERCHANT_UNLOAD_EXPIRY,
    ),
    needs=LaunchNeeds(
        WITH_CLIENT, fixture_files(CORE_INVENTORY),
        own_world=True,
        own_world_reason='修改维度商猫状态并验证主副手交付',
        modules=(ScriptModule('server', 'scripts/core_architecture.js'),),
    ),
)
def core_architecture_inventory(case):
    _ = case.client
    stage_arena(case)
    move_player(case, ARENA_POSITION)
    case.action('server', 'Probe.command("gamemode survival UsbProbe")')
    case.defer('server', '(Probe.player().closeContainer(), true)')
    wait_for(lambda: case.server.evaluate('Number(Probe.player().tickCount)'), lambda ticks: ticks > 60)

    for hand_check, offhand in ((SPECIMEN_BOX_MAINHAND, 'false'), (SPECIMEN_BOX_OFFHAND, 'true')):
        case.action('client', 'Probe.closeScreen()')
        case.action('server', f'Probe.archPrepareBox({offhand})')
        hand_expr = ('!Probe.client().player.getOffhandItem().isEmpty()'
                     if offhand == 'true' else '!Probe.client().player.getMainHandItem().isEmpty()')
        wait_for(lambda: case.client.evaluate(hand_expr), bool)
        with case.step(hand_check):
            dispatched = case.action('client', 'Probe.use()')
            case.expect('通过真实右键打开指定手标本箱',
                        lambda: case.server.evaluate('Probe.player().containerMenu.getSlot(0).hasItem()'),
                        bool, expected=True)
            result = case.action('server', 'Probe.archConsumeBoxTotem()')
        case.check(hand_check, result, dict(alive=True, consumed=True, moved=True, invalid=True))
        wait_for(lambda: case.client.evaluate('Probe.ready().tick'),
                 lambda tick: tick >= dispatched['tick'] + 4)

    smithing_results = {}
    for mode in ('QUICK_MOVE', 'PICKUP', 'SWAP'):
        case.equal('锻造配方生成预览', case.action('server', 'Probe.archOpenSmithing(false)'), True)
        with case.step(SMITHING_DELIVERY_MODES):
            smithing_results[mode] = case.action('server', f'Probe.archTakeSmithing("{mode}")')
    case.check(SMITHING_DELIVERY_MODES, smithing_results,
               {mode: dict(enchanted=True, emptyInputs=True, pending=False) for mode in ('QUICK_MOVE', 'PICKUP', 'SWAP')})
    case.equal('满背包仍可预览配方', case.action('server', 'Probe.archOpenSmithing(true)'), True)
    with case.step(FULL_INVENTORY_SMITHING):
        result = case.action('server', 'Probe.archTakeSmithing("QUICK_MOVE")')
    case.check(FULL_INVENTORY_SMITHING, result, dict(enchanted=False, emptyInputs=False, pending=True))
    case.action('server', '(Probe.player().closeContainer(), true)')

    bone_results = {}
    with case.step(NATURAL_BONE_MINING):
        for enchanted in ('false', 'true'):
            bone_results[enchanted] = case.action('server', f'Probe.archBreakBone({enchanted})')
    case.check(NATURAL_BONE_MINING, bone_results, {
        'false': dict(broken=True, cleared=True, emptyTool=False, bonus=False),
        'true': dict(broken=True, cleared=True, emptyTool=True, bonus=True),
    })

    sherd = 'unsuspiciousblock:unfired_decorated_sherd'
    with case.step(POTTERY_WHEEL_SETTLEMENT):
        preview = case.action('server', 'Probe.archPottery()')
    case.await_check(
        POTTERY_WHEEL_SETTLEMENT,
        lambda: {'preview': preview, **case.server.evaluate('Probe.archPotteryResult()')},
        dict(preview=sherd, output=sherd, water='minecraft:glass_bottle', clayEmpty=True),
    )

    with case.step(MERCHANT_UNLOAD_EXPIRY):
        prepared = case.action('server', 'Probe.archPrepareMerchant()')
    case.await_check(
        MERCHANT_UNLOAD_EXPIRY,
        lambda: dict(prepared=prepared, occupiedAfterExpiry=case.server.evaluate('Probe.archMerchantOccupied()')),
        dict(prepared=dict(spawned=True, unloaded=True, occupied=True), occupiedAfterExpiry=False),
    )


def _write_architecture_fixtures(case):
    pack = case.runtime.directory / 'server/world/datapacks/usb_probe/data/usb_probe'
    def loot(path, entries, kind='minecraft:generic'):
        write_json(pack / ('loot_table/' + path + '.json'),
                   {'type': kind, 'pools': [{'rolls': 1, 'entries': entries}]})

    def item(name, **fields):
        return {'type': 'minecraft:item', 'name': f'minecraft:{name}', **fields}

    def reference(value):
        return {'type': 'minecraft:loot_table', 'value': value}

    def composite(kind, *entries):
        return {'type': f'minecraft:{kind}', 'children': entries}

    miss = [{'condition': 'minecraft:random_chance', 'chance': 0}]
    leaf = 'usb_probe:archaeology/architecture_leaf'
    loot('archaeology/architecture_leaf', [item('diamond')], 'minecraft:archaeology')
    ordered = [
        composite('alternatives', item('iron_ingot', conditions=miss), item('apple')),
        composite('sequence', item('book'), item('emerald', conditions=miss), item('gold_ingot')),
        composite('group', item('feather', weight=0), item('coal')),
        reference({'pools': [{'rolls': 1, 'entries': [reference(leaf)]}]}),
    ]
    write_json(pack / 'loot_table/archaeology/architecture_ordered.json',
               {'type': 'minecraft:archaeology', 'pools': [{'rolls': 1, 'entries': [entry]} for entry in ordered]})
    gated = [{'condition': 'minecraft:weather_check', 'raining': True}]
    loot('archaeology/architecture_conditional', [
        composite('alternatives', item('iron_ingot', conditions=gated), item('apple')),
        composite('sequence', item('book'), item('emerald', conditions=gated), item('gold_ingot')),
    ], 'minecraft:archaeology')

    write_graph_fixtures(pack)
    config = case.runtime.directory / 'server/world/serverconfig/unsuspiciousblock-loot-tracking.json'
    config.parent.mkdir(parents=True, exist_ok=True)
    settings = json.loads(config.read_text(encoding='utf-8')) if config.exists() else {'schema_version': 1}
    rules = settings.get('additional_tracking_rules', [])
    extra_roots = [f'usb_probe:architecture_graph/{entry}' for entry in ('leaf', '4_a', '9_a', '12_a', 'different_root')]
    settings['additional_tracking_rules'] = list(dict.fromkeys([*rules, *extra_roots]))
    write_json(config, settings)


ORDERED_LOOT = Check('ordered-loot', '组合条目、零权重、内联引用夹具', '实际掉落与目录投影')


@probe(
    'core-architecture-catalog', purpose='目录、组合条目与引用投影', order=3,
    required=(ORDERED_LOOT,),
    needs=LaunchNeeds(
        fixtures=fixture_files(CORE_CATALOG),
        own_world=True,
        own_world_reason='动态改写数据包与损坏分类文件触发目录失败与恢复',
        modules=(ScriptModule('server', 'scripts/core_architecture.js'),),
    ),
)
def core_architecture_catalog(case):
    _write_architecture_fixtures(case)
    case.reload_resources(label='数据包实际发布新目录', timeout=90)
    case.action('server', 'Probe.command("usb journal catalog rebuild")')
    healthy = case.expect('基准测量已缓存', lambda: case.server.evaluate('Probe.archCatalogState()'),
                          lambda state: state['cached'] and not state['busy'],
                          expected={'cached': True, 'busy': False})
    with case.step(ORDERED_LOOT):
        result = case.action('server', 'Probe.archCatalogTable("usb_probe:archaeology/architecture_ordered")')
    case.check(ORDERED_LOOT, result['drops'],
               ['minecraft:apple', 'minecraft:book', 'minecraft:coal', 'minecraft:diamond'])
    case.equal('内联表中的具名引用成为目录子表', result['child'], True)
    case.equal('零权重零质量条目被静态剔除', 'minecraft:feather' not in result['staticItems'], True)
    case.equal('常量失败前项折叠后回退分支无需否定条件',
               'minecraft:iron_ingot' not in result['staticItems']
               and 'NOT' not in result['staticItems']['minecraft:apple']['gating'], True)
    case.equal('序列遇到常量失败条件即短路停止并剪除后项',
               'minecraft:emerald' not in result['staticItems']
               and 'minecraft:gold_ingot' not in result['staticItems'], True)
    for dropped in ('minecraft:apple', 'minecraft:book', 'minecraft:coal', 'minecraft:diamond'):
        case.equal(f'真实掉落项 {dropped} 具备有效正概率',
                   result['staticItems'][dropped]['upper'] > 0, True)

    conditional = case.action('server', 'Probe.archCatalogTable("usb_probe:archaeology/architecture_conditional")')
    case.equal('动态条件回退分支继承前项否定条件',
               'NOT' in conditional['staticItems']['minecraft:apple']['gating'], True)
    case.equal('动态条件序列后项继承前项成功条件',
               'LEAF' in conditional['staticItems']['minecraft:gold_ingot']['gating'], True)

    for name in ('leaf', '4_a', '9_a', '12_a'):
        result = case.server.evaluate(f'Probe.archProjectGraph("usb_probe:architecture_graph/{name}")')
        case.equal(f'共享后缀 {name} 的物品集合', result['items'], ['minecraft:stone'])
        case.equal(f'共享后缀 {name} 的获取路径', result['paths'], 1 if name == 'leaf' else 2)
    different = case.server.evaluate('Probe.archProjectGraph("usb_probe:architecture_graph/different_root")')
    case.equal('继承条件或函数不同的路径各自保留', different['paths'], 2)

    _verify_catalog_rebuild_failure(case, healthy)
    before = catalog_generation(case.server)
    case.action('server', 'Probe.command("usb journal catalog rebuild")')
    case.expect('强制重建发布新目录', lambda: catalog_generation(case.server), lambda value: value > before,
                expected={'generationGreaterThan': before})


MERCHANT_VALID_OFFERS = Check('merchant-valid-offers', '固定种子和交易夹具', '真实商人报价')


@probe(
    'merchant-trade-pool', purpose='商人交易权重与无效条目', order=4,
    required=(MERCHANT_VALID_OFFERS,),
    needs=LaunchNeeds(
        fixtures=fixture_files(MERCHANT),
        modules=(ScriptModule('server', 'scripts/core_architecture.js'),),
    ),
)
def merchant_trade_pool(case):
    with case.step(MERCHANT_VALID_OFFERS):
        offers = set(case.action('server', 'Probe.archTradeOffers()'))
    fixture_items = {'minecraft:end_stone', 'minecraft:amethyst_shard', 'minecraft:air', 'minecraft:barrier'}
    case.check(MERCHANT_VALID_OFFERS, sorted(offers.intersection(fixture_items)),
               ['minecraft:amethyst_shard', 'minecraft:end_stone'], observation=sorted(offers))


def _verify_catalog_rebuild_failure(case, healthy):
    query = 'Probe.archCatalogState()'
    failure = case.runtime.directory / 'server/world/datapacks/usb_probe/data/usb_probe/journal_categories/too_long.json'
    # 分类仍能读入，但目录 wire codec 会拒绝超过 writeUtf 长度的文本。
    write_json(failure, {'fallback': 'x' * 32768})
    failed = 'Java.loadClass("com.meteorite.tools.probe.server.LootCatalogProbe").rebuildFailed()'
    try:
        case.reload_resources(wait_generation=False)
        case.expect('候选目录构建确实失败', lambda: case.server.evaluate(failed), bool, expected=True)
        expected = dict(healthy, canExecute=False, failed=True)
        case.equal('资源已切换，保留快照和概率缓存', case.server.evaluate(query), expected)
        case.action('server', 'Probe.command("usb journal catalog rebuild")')
        case.equal('强制重建失败保留相同快照和缓存', case.server.evaluate(query), expected)
    finally:
        failure.unlink()
    case.reload_resources(timeout=45, label='移除坏资源后恢复目录')


RESTORED_DEADLINES = Check('restored-deadlines', '第一次迁移核对的截止时间', '第二次重启读取的存档')


@probe(
    'core-architecture-storage', purpose='旧档迁移与重启持久化', order=5,
    required=(RESTORED_DEADLINES,),
    needs=LaunchNeeds(
        own_world=True,
        own_world_reason='写入旧版 .dat 存档并多次停服重启验证迁移',
        modules=(ScriptModule('server', 'scripts/core_architecture.js'),),
    ),
)
def core_architecture_storage(case):
    fixtures = case.runtime.directory / 'architecture_legacy'
    fixtures.mkdir()
    case.action('server', f'Probe.archWriteLegacyState({json.dumps(str(fixtures))})')
    if 'client' in case.runtime.controls:
        case.runtime.stop('client')
    case.runtime.stop('server')
    world_data = case.runtime.directory / 'server/world/data'
    for fixture in fixtures.iterdir():
        shutil.copyfile(fixture, world_data / fixture.name)
    case.runtime.start('server')
    migrated = case.action('server', 'Probe.archReadLegacyState()')
    case.equal('旧档商人和淘洗点恢复有效截止时间',
               migrated['occupied'] and min(migrated['merchantDeadline'], migrated['shimmerDeadline']) > migrated['time'], True)
    with case.step(RESTORED_DEADLINES):
        case.restart_server()
        restored = case.action('server', 'Probe.archReadLegacyState()')
    deadlines = ('merchantDeadline', 'shimmerDeadline')
    case.check(RESTORED_DEADLINES, {key: restored[key] for key in deadlines}, {key: migrated[key] for key in deadlines})
