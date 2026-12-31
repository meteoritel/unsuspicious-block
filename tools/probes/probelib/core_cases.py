"""核对发布物、物品交互、目录和持久化。"""
from pathlib import Path
import json
import shutil

from .cases import catalog_generation
from .definition import LaunchNeeds, ScriptModule, WITH_CLIENT, probe
from .fixtures import CORE_CATALOG, CORE_INVENTORY, fixture_files, write_graph_fixtures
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
    path = case.runtime.directory / 'creative-tab.png'
    capture = capture_frame(case, path)
    capture.update(relative=path.name, purpose='acceptance', actionId=case.last_action, scene='natural')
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


INVENTORY_NEEDS = LaunchNeeds(
    WITH_CLIENT, fixture_files(CORE_INVENTORY),
    modules=(ScriptModule('server', 'scripts/core_architecture.js'),),
)


def _prepare_inventory(case):
    with case.step(label='布置生存模式交互场地', purpose='setup'):
        case.client
        stage_arena(case)
        move_player(case, ARENA_POSITION)
        case.action('server', 'Probe.command("gamemode survival UsbProbe")')
        case.defer('server', '(Probe.player().closeContainer(), true)')


SPECIMEN_BOX_MAINHAND = Check('specimen-box-mainhand', '主手右键使用标本箱后触发图腾与快捷取物', '服务端容器及玩家背包')
SPECIMEN_BOX_OFFHAND = Check('specimen-box-offhand', '副手右键使用标本箱后触发图腾与快捷取物', '服务端容器及玩家背包')


def _use_specimen_box(case, check, *, offhand):
    _prepare_inventory(case)
    with case.step(label='装备含图腾的标本箱', purpose='setup'):
        wait_for(lambda: case.server.evaluate('Number(Probe.player().tickCount)'), lambda ticks: ticks > 60)
        case.defer('server', 'Probe.player().removeAllEffects()')
        case.action('client', 'Probe.closeScreen()')
        case.action('server', f'Probe.archPrepareBox({json.dumps(offhand)})')
        box = 'unsuspiciousblock:specimen_box'
        empty = 'minecraft:air'
        hands = [empty, box] if offhand else [box, empty]
        query = ("[Probe.client().player.getMainHandItem(), Probe.client().player.getOffhandItem()]"
                 ".map(function(stack) { return String(Probe.type('net.minecraft.core.registries.BuiltInRegistries')"
                 ".ITEM.getKey(stack.getItem())); })")
        case.expect('客户端主手与副手物品', lambda: case.client.evaluate(query),
                    lambda actual: actual == hands, expected=hands)
    with case.step(check):
        dispatched = case.action('client', 'Probe.use()', path='client-key')
        slots = ['minecraft:totem_of_undying', 'minecraft:stone']
        contents = ('Probe.player().containerMenu === Probe.player().inventoryMenu ? null : '
                    '[Probe.archItemId(Probe.player().containerMenu.getSlot(0).getItem()), '
                    'Probe.archItemId(Probe.player().containerMenu.getSlot(1).getItem())]')
        case.expect('右键打开标本箱后的图腾与取物槽', lambda: case.server.evaluate(contents),
                    lambda actual: actual == slots, expected=slots)
        result = case.action('server', 'Probe.archConsumeBoxTotem()')
        case.check(check, result, dict(alive=True, consumed=True, moved=True, invalid=True))
    wait_for(lambda: case.client.evaluate('Probe.ready().tick'),
             lambda tick: tick >= dispatched['tick'] + 4)


@probe('specimen-box-mainhand', purpose='主手标本箱图腾与快捷取物', order=2,
       required=(SPECIMEN_BOX_MAINHAND,), needs=INVENTORY_NEEDS)
def specimen_box_mainhand(case):
    _use_specimen_box(case, SPECIMEN_BOX_MAINHAND, offhand=False)


@probe('specimen-box-offhand', purpose='副手标本箱图腾与快捷取物', order=2,
       required=(SPECIMEN_BOX_OFFHAND,), needs=INVENTORY_NEEDS)
def specimen_box_offhand(case):
    _use_specimen_box(case, SPECIMEN_BOX_OFFHAND, offhand=True)


SMITHING_QUICK_MOVE = Check('smithing-quick-move', '快捷移动锻造结果并消耗材料', '锻造菜单与玩家背包')
SMITHING_PICKUP = Check('smithing-pickup', '拾取锻造结果并消耗材料', '锻造菜单与光标物品')
SMITHING_SWAP = Check('smithing-swap', '交换锻造结果并消耗材料', '锻造菜单与玩家背包')
FULL_INVENTORY_SMITHING = Check('full-inventory-smithing', '满背包时保留锻造输入', '锻造菜单结算后的库存')


def _take_smithing(case, check, mode):
    _prepare_inventory(case)
    with case.step(check):
        case.equal('锻造配方生成预览', case.action('server', 'Probe.archOpenSmithing(false)'), True)
        result = case.action('server', f'Probe.archTakeSmithing("{mode}")')
    case.check(check, result, dict(enchanted=True, emptyInputs=True, pending=False))


@probe('smithing-quick-move', purpose='快捷移动锻造结果', order=2,
       required=(SMITHING_QUICK_MOVE,), needs=INVENTORY_NEEDS)
def smithing_quick_move(case):
    _take_smithing(case, SMITHING_QUICK_MOVE, 'QUICK_MOVE')


@probe('smithing-pickup', purpose='拾取锻造结果', order=2, required=(SMITHING_PICKUP,), needs=INVENTORY_NEEDS)
def smithing_pickup(case):
    _take_smithing(case, SMITHING_PICKUP, 'PICKUP')


@probe('smithing-swap', purpose='交换锻造结果', order=2, required=(SMITHING_SWAP,), needs=INVENTORY_NEEDS)
def smithing_swap(case):
    _take_smithing(case, SMITHING_SWAP, 'SWAP')


@probe('smithing-full-inventory', purpose='满背包锻造保留输入', order=2,
       required=(FULL_INVENTORY_SMITHING,), needs=INVENTORY_NEEDS)
def smithing_full_inventory(case):
    _prepare_inventory(case)
    with case.step(FULL_INVENTORY_SMITHING):
        case.equal('满背包仍可预览配方', case.action('server', 'Probe.archOpenSmithing(true)'), True)
        result = case.action('server', 'Probe.archTakeSmithing("QUICK_MOVE")')
    case.check(FULL_INVENTORY_SMITHING, result, dict(enchanted=False, emptyInputs=False, pending=True))


NATURAL_BONE_PLAIN = Check('natural-bone-plain', '普通镐采掘自然骨块无额外骨头掉落', '维度骨块追踪与掉落实体')
NATURAL_BONE_ENCHANTED = Check('natural-bone-enchanted', '附魔镐耗尽时仍额外掉落骨头', '维度骨块追踪与掉落实体')


@probe('natural-bone-plain', purpose='普通镐采掘自然骨块', order=2,
       required=(NATURAL_BONE_PLAIN,), needs=INVENTORY_NEEDS)
def natural_bone_plain(case):
    _prepare_inventory(case)
    with case.step(NATURAL_BONE_PLAIN):
        result = case.action('server', 'Probe.archBreakBone(false)')
    case.check(NATURAL_BONE_PLAIN, result, dict(broken=True, cleared=True, emptyTool=False, bonus=False))


@probe('natural-bone-enchanted', purpose='附魔镐采掘自然骨块', order=2,
       required=(NATURAL_BONE_ENCHANTED,), needs=INVENTORY_NEEDS)
def natural_bone_enchanted(case):
    _prepare_inventory(case)
    with case.step(NATURAL_BONE_ENCHANTED):
        result = case.action('server', 'Probe.archBreakBone(true)')
    case.check(NATURAL_BONE_ENCHANTED, result, dict(broken=True, cleared=True, emptyTool=True, bonus=True))


POTTERY_WHEEL_SETTLEMENT = Check('pottery-wheel-settlement', '陶轮预览产出与消耗返还状态', '陶轮方块实体')


@probe('pottery-wheel-settlement', purpose='陶轮产出、消耗与返还', order=2,
       required=(POTTERY_WHEEL_SETTLEMENT,), needs=INVENTORY_NEEDS)
def pottery_wheel_settlement(case):
    _prepare_inventory(case)
    sherd = 'unsuspiciousblock:unfired_decorated_sherd'
    with case.step(POTTERY_WHEEL_SETTLEMENT):
        preview = case.action('server', 'Probe.archPottery()')
    case.await_check(
        POTTERY_WHEEL_SETTLEMENT,
        lambda: {'preview': preview, **case.server.evaluate('Probe.archPotteryResult()')},
        dict(preview=sherd, output=sherd, water='minecraft:glass_bottle', clayEmpty=True),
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
    case.equal('旧档淘洗点恢复有效截止时间', migrated['shimmerDeadline'] > migrated['time'], True)
    with case.step(RESTORED_DEADLINES):
        case.restart_server()
        restored = case.action('server', 'Probe.archReadLegacyState()')
    case.check(RESTORED_DEADLINES, restored['shimmerDeadline'], migrated['shimmerDeadline'])
