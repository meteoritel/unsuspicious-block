"""采集用实际扫描、取物和目录交互准备的考古笔记素材。"""
import json

from . import wiki_scenes
from .definition import LaunchNeeds, ScriptModule, WITH_CLIENT, probe
from .fixtures import WIKI_JOURNAL, fixture_files
from .scenes import move_player, require_blocks
from .verdicts import Check, wait_for


SIZE = [2712, 1620]
DESERT_TABLE = 'minecraft:archaeology/desert_pyramid'
RIVER_TABLE = 'unsuspiciousblock:gameplay/panning/river'
LABEL_PREFIX = 'screen.unsuspiciousblock.archaeology_journal.simulation.'
JOURNAL_SCREEN = 'ArchaeologyJournalScreen'
ESCAPE = 256


def prepare_journal(case, language):
    sand = ((21, 100, 0), (22, 100, 0), (23, 100, 0))
    require_blocks(case, *((pos, 'minecraft:suspicious_sand') for pos in sand),
                   ((20, 100, 0), 'minecraft:chest'))
    desert = json.dumps(DESERT_TABLE)
    case.action('server', f'Probe.equipScan({desert})')
    for x, y, z in sand:
        wiki_scenes.look_at(case, [22.0, 100.0, -3.0], [x + .5, y + .5, z + .5], face='north', reader=True)
        dispatched = case.action('client', 'Probe.use()')
        state = f'WikiJournal.blockLoot({x},{y},{z})'
        case.expect(f'沙堆 {(x, y, z)} 已扫描并生成战利品', lambda: case.server.evaluate(state),
                    lambda value: value is not None and value['scanned'] and value['count'] > 0,
                    expected={'scanned': True, 'count': '大于零'})
        wait_for(lambda: case.client.evaluate('Probe.ready()'), lambda value: value['tick'] >= dispatched['tick'] + 4)
        case.action('client', 'Probe.use()')
        case.expect('战利品已取出', lambda: case.server.evaluate(state),
                    lambda value: value is not None and value['count'] == 0, expected=0)

    wiki_scenes.look_at(case, [20.5, 100.0, -2.5], [20.5, 100.5, .5], face='north')
    case.action('client', 'Probe.use()')
    case.expect('打开真实宝箱', lambda: case.client.evaluate('Probe.screenName()'),
                lambda screen: bool(screen and screen.endswith('ContainerScreen')), expected='ContainerScreen')
    moved = case.action('client', 'WikiJournal.takeChestLoot()')
    case.equal('已从宝箱移取物品', moved > 0, True)
    case.action('client', '(Probe.client().player.closeContainer(), Probe.closeScreen())')

    def journal():
        return case.server.evaluate(f'Probe.journal({desert})')

    log = case.expect('扫描与取物生成沙漠神殿日志', journal, lambda value: bool(value['logs']),
                      expected=DESERT_TABLE)['logs'][0]['id']
    note = '东侧沙柱旁的可疑沙堆' if language == 'zh_cn' else 'Suspicious sand beside the east pillar'
    case.action('server', f'WikiJournal.annotate({desert}, {json.dumps(log)}, {json.dumps(note)})')
    case.expect('发掘日志已保存备注', journal,
                lambda value: any(entry['id'] == log and entry['note'] == note for entry in value['logs']),
                expected=note)

    # 河流表用正式指令解锁，以固定装备门槛和宽屏条件卡片的展示输入。
    unlocked = case.action('server', f'Probe.command("execute as UsbProbe run usb journal unlock items {RIVER_TABLE}")')
    case.equal('解锁河流表命令生效', unlocked > 0, True)
    case.action('server', '(Probe.command("item replace entity UsbProbe weapon.mainhand with minecraft:air"), '
                'Probe.command("item replace entity UsbProbe weapon.offhand with minecraft:air"))')
    case.expect('截图前已清空双手物品',
                lambda: case.server.evaluate('[Probe.player().getMainHandItem().isEmpty(), Probe.player().getOffhandItem().isEmpty()]'),
                lambda pair: pair == [True, True], expected=[True, True])
    move_player(case, [26.5, 100.0, -3.8], [-6.0, 8.0])
    case.action('client', '(Probe.client().gui.getChat().clearMessages(false), Probe.dismissNotifications(), true)')
    case.action('client', 'Probe.openJournal()')
    case.expect('打开考古笔记', lambda: case.client.evaluate('Probe.screenName()'),
                lambda screen: bool(screen and screen.endswith(JOURNAL_SCREEN)), expected=JOURNAL_SCREEN)
    case.expect('客户端收到沙漠神殿日志摘要', lambda: case.client.evaluate(f'Probe.journal({desert})'),
                lambda value: value['unlocked'] and value['history'] is not None, expected=DESERT_TABLE)
    return log


def wait_for_probabilities(case, table):
    case.expect('收到表概率', lambda: case.client.evaluate(f'Probe.simulationState({json.dumps(table)})'),
                lambda state: state is not None and state['status'] == 'cached', expected=table, timeout=60)


def click_node_center(case, node):
    clip = node['clip']
    location = json.dumps({'x': clip['x'] + clip['width'] / 2, 'y': clip['y'] + clip['height'] / 2})
    case.action('client', f'(Probe.pointer("press", {location}), Probe.pointer("release", {location}))')


JOURNAL_SCREENS = Check('journal-screens', '考古笔记素材文件名', '实际保存的 PNG 和帧回执')


@probe(
    'wiki-journal-screenshot', purpose='考古笔记目录、网格、日志、场景和浮层截图', order=25,
    surface='gui',
    required=(JOURNAL_SCREENS,),
    needs=LaunchNeeds(
        WITH_CLIENT, fixture_files(WIKI_JOURNAL),
        own_world=True,
        own_world_reason='构建独立笔记解锁记录与双语截图素材',
        modules=(
            ScriptModule('both', 'scripts/wiki_journal.js'),
            ScriptModule('client', 'scripts/simulation.js'),
        ),
    ),
    asset=True,
)
def journal_screenshot(case):
    language = wiki_scenes.prepare_scene(case, 'workshop', SIZE, 60, (16, -5, 37, 7),
                                         'function usb_probe:wiki/journal')
    log = prepare_journal(case, language)
    files = {scene: f'journal-{scene}-{language}.png' for scene in ('overview', 'unlocked', 'log', 'locked', 'scenario')}
    prefix = language[:2]
    files.update({scene: f'{prefix}-journal-{scene}.png' for scene in ('loadout', 'workbench', 'item-detail')})

    def capture(scene):
        case.stable_layout()
        with case.step(JOURNAL_SCREENS):
            screen = wiki_scenes.capture_screen(case, files[scene], SIZE)
        case.equal('截图为考古笔记', screen, JOURNAL_SCREEN)

    capture('overview')
    case.click('category/unsuspiciousblock:brushing')
    case.click(f'table/{DESERT_TABLE}')
    case.click('journal/tab/archaeology')
    wait_for_probabilities(case, DESERT_TABLE)
    capture('unlocked')

    case.click('journal/tab/log')
    case.expect('客户端收到带备注的发掘日志',
                lambda: case.client.evaluate(f'Probe.journal({json.dumps(DESERT_TABLE)})')['logs'],
                lambda entries: any(entry['id'] == log and entry['note'] for entry in entries), expected=log)
    case.click(f'log/{log}')
    capture('log')
    case.click('journal/log-back')

    # 目录隐藏未解锁表的身份，用可见的匿名目录行进入防剧透页。
    nodes = case.stable_layout()['nodes']
    locked = next((node for node in nodes if node['kind'] == 'CONTROL' and node['visible']
                   and not node['key'] and not node['text'] and not node['enabled']
                   and node['clip']['height'] > 10 and node['clip']['width'] > 60), None)
    case.equal('目录存在可见未解锁表', locked is not None, True)
    click_node_center(case, locked)
    case.click('journal/tab/archaeology')
    capture('locked')

    case.click('journal/directory-back')
    case.click('category/unsuspiciousblock:panning')
    case.click(f'table/{RIVER_TABLE}')
    case.click('journal/tab/scenario')
    wait_for_probabilities(case, RIVER_TABLE)
    capture('scenario')

    def label(key):
        return case.client.evaluate(f'Probe.label({json.dumps(key)})')

    case.click({'name': label(LABEL_PREFIX + 'params.title')})
    capture('loadout')
    case.action('client', f'Probe.key({ESCAPE}, 0)')

    case.click({'name': label(LABEL_PREFIX + 'frame.expand')})
    river_name = label('biome.minecraft.river')
    river = next((node for node in case.stable_layout()['nodes'] if node['visible'] and node['text'] == river_name
                  and node['clip']['width'] > 0 and node['clip']['height'] > 0), None)
    case.equal('宽屏场景存在可见河流群系按钮', river is not None, True)
    click_node_center(case, river)
    wait_for_probabilities(case, RIVER_TABLE)
    capture('workbench')
    case.action('client', f'Probe.key({ESCAPE}, 0)')

    case.click('journal/tab/archaeology')
    keys = [node['key'] for node in case.stable_layout()['nodes'] if node['visible'] and node['key'].startswith('item:')
            and node['clip']['width'] > 0 and node['clip']['height'] > 0]
    case.equal('河流网格有物品热点', bool(keys), True)
    preferred = ('sheaf_pottery_sherd', 'ancient_coin', 'clay_ball')
    case.click(next((key for key in keys if any(item in key for item in preferred)), keys[0]))
    capture('item-detail')
    saved_on_disk = sorted(
        filename for filename in files.values()
        if (case.runtime.directory / filename).is_file() and (case.runtime.directory / filename).stat().st_size > 0
    )
    case.check(JOURNAL_SCREENS, saved_on_disk, sorted(files.values()))
