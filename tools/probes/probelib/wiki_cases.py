"""在真实客户端采集 Wiki 工作台和扫描场景。"""
import json

from .definition import LaunchNeeds, ScriptModule, WITH_CLIENT, probe
from .fixtures import WIKI_SCAN, WIKI_WORKSHOP, fixture_files
from .scenes import require_blocks
from .screenshots import capture_f2
from .verdicts import Check, wait_for
from .wiki_scenes import capture_screen, look_at, move_camera, prepare_scene


STATIONS = {
    'anvil': (19, 'AnvilScreen'),
    'enchanting': (26, 'EnchantmentScreen'),
    'grindstone': (34, 'GrindstoneScreen'),
}
TOOLTIP_TITLES = {
    'zh_cn': {'anvil': '铁砧预览', 'grindstone': '砂轮预览'},
    'en_us': {'anvil': 'Anvil Preview', 'grindstone': 'Grindstone Preview'},
}
EXPECTED_TARGETS = {
    (0, 103, 2): ('unsuspiciousblock:ancient_coin', 3),
    (-2, 105, 5): ('minecraft:emerald', 1),
    (2, 105, 1): ('minecraft:archer_pottery_sherd', 1),
    (-2, 101, 1): ('unsuspiciousblock:ancient_coin', 1),
    (2, 101, 1): ('minecraft:diamond', 1),
    (1, 105, 5): ('unsuspiciousblock:ancient_coin', 2),
    (-1, 103, 5): ('minecraft:prize_pottery_sherd', 1),
    (2, 103, 1): ('minecraft:archer_pottery_sherd', 1),
    (0, 101, 1): ('unsuspiciousblock:ancient_coin', 1),
}


WORKSHOP_SCREENS = Check('workshop-screens', '三个独立工作台的界面类型', 'UI Kit 的实际 Screen 回执')


@probe(
    'wiki-workshop-screenshot', purpose='猫之瞳铁砧、附魔台和砂轮截图', order=23,
    surface='gui',
    required=(WORKSHOP_SCREENS,),
    needs=LaunchNeeds(
        WITH_CLIENT, fixture_files(WIKI_WORKSHOP),
        own_world=True,
        own_world_reason='固定沙漠布景与纯净无干扰工作台截图场景',
        wiki_desert=True,
        modules=(ScriptModule('both', 'scripts/wiki_scenes.js'),),
    ),
    asset=True,
)
def workshop_screenshot(case):
    size = [1784, 1224]
    language = prepare_scene(case, 'workshop', size, 60, (16, -5, 37, 7))
    require_blocks(case, ((19, 100, 0), 'minecraft:anvil'),
                   ((26, 100, 0), 'minecraft:enchanting_table'), ((34, 100, 0), 'minecraft:grindstone'))
    observed = []
    for name, (x, screen) in STATIONS.items():
        case.action('server', 'Intro.carryEye()')
        if name == 'enchanting':
            rolls = case.action('server', 'Intro.enchantmentSeed()')
        look_at(case, [x + .5, 100, -2.6], [x + .5, 100.55, .5])
        with case.step(WORKSHOP_SCREENS):
            case.action('client', 'Probe.use()')
        menu = lambda: case.client.evaluate('Intro.menu()')
        case.expect('打开真实工作台', menu, lambda value: value is not None and value['name'].endswith(screen),
                    expected=screen)
        active = case.action('server', f'Intro.fillMenu({json.dumps(name)})')
        case.expect('客户端同步工作台输入槽', menu, lambda value: value is not None
                    and (value['id'], value['left'], value['right']) == (active['menu'], active['left'], active['right']),
                    expected=active)
        if name == 'enchanting':
            case.expect('猫之瞳揭示真实附魔候选', lambda: case.client.evaluate('Intro.enchantmentOffer(2)'),
                        lambda offer: offer is not None and offer['cost'] == 30
                        and sorted(entry['id'] for entry in offer['entries']) == sorted(rolls), expected=rolls)
            case.action('client', 'Intro.enchantHover(2)')
        else:
            case.action('client', 'Intro.hoverSlot(2)')
            title = TOOLTIP_TITLES[language][name]
            case.expect('输出槽出现猫之瞳预览', lambda: case.client.evaluate('Intro.resultTooltip()'),
                        lambda lines: lines is not None and title in lines, expected=title)
        case.action('client', 'Probe.dismissNotifications()')
        observed.append(capture_screen(case, f'eye_of_cat_{name}.png', size))
        case.action('server', '(Probe.player().closeContainer(), true)')
        wait_for(lambda: case.client.evaluate('Probe.ready()'), lambda value: value['screen'] is None)
    case.check(WORKSHOP_SCREENS, observed, [screen for _, screen in STATIONS.values()])


SCAN_TARGETS = Check('scan-targets', '场景中固定坐标、物品和数量', '客户端实际范围扫描结果')


@probe(
    'wiki-reader-screenshot', purpose='可疑读取器范围扫描 HUD 截图', order=24,
    surface='gui',
    required=(SCAN_TARGETS,),
    needs=LaunchNeeds(
        WITH_CLIENT, fixture_files(WIKI_SCAN),
        own_world=True,
        own_world_reason='固定沙漠布景与高视野干净扫描截图场景',
        wiki_desert=True,
        modules=(ScriptModule('both', 'scripts/wiki_scenes.js'),),
    ),
    asset=True,
)
def scan_screenshot(case):
    size = [1920, 1120]
    prepare_scene(case, 'scan', size, 55, (-24, -24, 24, 30))
    case.action('server', 'Intro.equipReader()')
    case.action('server', 'Intro.dune(-7, -8, 7, 6, 6)')
    case.action('server', 'Intro.dune(-15, 12, 7, 9, 4)')
    case.action('server', 'Intro.dune(15, 14, 10, 8, 5)')
    case.action('server', 'Intro.dune(1, 24, 10, 8, 4)')
    require_blocks(case, *((pos, 'minecraft:suspicious_sand') for pos in EXPECTED_TARGETS))
    look_at(case, [0.5, 102, -3.5], [0.5, 103.5, 0], face='north', reader=True)
    with case.step(SCAN_TARGETS):
        case.action('client', 'Probe.use()')
    scan = lambda: case.client.evaluate('Intro.scan()')
    snapshot = case.expect('收到范围扫描结果', scan,
                           lambda value: value['range'] and len(value['targets']) == len(EXPECTED_TARGETS),
                           expected='全部埋藏目标')
    seen = [[entry['pos'], entry['id'], entry['count']] for entry in snapshot['targets']]
    expected = [[list(pos), item, count] for pos, (item, count) in EXPECTED_TARGETS.items()]
    case.check(SCAN_TARGETS, sorted(seen), sorted(expected), observation=snapshot)
    move_camera(case, (-6.5, 106, -7.5), (0.5, 103.73, 2.5))
    case.expect('扫描画面聚焦古代金币', scan, lambda value: value['focused'] == [0, 103, 2] and value['alpha'] >= .95,
                expected=[0, 103, 2])
    case.action('client', 'Probe.dismissNotifications()')
    path = case.runtime.directory / 'suspicious_reader_scan.png'
    case.record['phase'] = 'capture'
    frame = capture_f2(case.runtime.directory / 'client/screenshots', path, timeout=25,
                       press=lambda: case.action('client', 'Probe.pressF2()'))
    case.record['screenshots'].append(dict(frame, relative=path.name, purpose='asset', actionId=case.last_action))
    case.equal('F2 截取世界画面', frame['screen'], None)
    case.equal('F2 后扫描 HUD 仍可见', scan()['alpha'] > 0, True)
    case.equal('截图画幅', [frame['width'], frame['height']], size)
