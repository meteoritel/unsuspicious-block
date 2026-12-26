"""UI 回归场景只描述目标、操作和结果；输入、几何及证据复用既有 Case。"""
from dataclasses import replace
import json

from .autojs import ProbeError
from .definition import LaunchNeeds, ScriptModule, WITH_CLIENT, probe
from .fixtures import UI_EVOLUTION, fixture_files
from .journal_scenes import (
    JOURNAL_UI, SCAN_TABLE, active_log_detail, ensure_discovered_table,
    ensure_scanned_table, open_log_list, select_probe_table,
)
from .verdicts import Check, wait_for


UI_EVOLUTION_TABLE = 'usb_probe:archaeology/ui_evolution'


def _nodes(case, **selector):
    return [node for node in case.stable_layout()['nodes']
            if all(node[key] == value for key, value in selector.items())]


def _node(case, selector):
    values = _nodes(case, **selector)
    if len(values) != 1:
        raise ProbeError(f'选择器需要唯一目标: {selector}; 匹配={values}')
    return values[0]


def _label(case, key):
    return case.client.evaluate(f'Probe.label({json.dumps(key)})')


def _control(case, key):
    return dict(kind='CONTROL', name=_label(case, key))


def _key(case, code, modifiers=0):
    case.action('client', f'Probe.key({code},{modifiers})')


def _tab_to(case, selector):
    # 通过普通 Tab 遍历；不直接设置焦点或调用 reveal，因而可验证正文自动滚入。
    limit = len(case.stable_layout()['nodes']) + 1
    for _ in range(limit):
        node = _node(case, selector)
        if node['focused']:
            return node
        _key(case, 258)
    raise AssertionError(f'Tab 无法到达: {selector}')


def _fully_visible(node):
    clip = node['clip']
    return clip['width'] > 0 and clip['height'] == node['height'] and clip['y'] == node['y']


MEMBER_LOG_DETAIL = Check('member-log-detail', '本次真实点击的日志身份', '客户端活动详情')


@probe(
    'ui-member-tree', purpose='焦点、模态和活动输入树', order=9,
    surface='gui',
    required=(MEMBER_LOG_DETAIL,),
    needs=JOURNAL_UI,
    suites=('journal-ui',),
)
def ui_member_tree(case):
    table = SCAN_TABLE
    taken, _ = ensure_scanned_table(case, table)
    select_probe_table(case, table)
    open_log_list(case)
    entry_key = 'log/' + taken['logs'][-1]['id']
    detail_key = 'log/coordinates/' + taken['logs'][-1]['id']
    with case.step(MEMBER_LOG_DETAIL):
        case.click(entry_key)
    case.check(MEMBER_LOG_DETAIL, active_log_detail(case), detail_key)
    case.screenshot('detail-member')
    case.click('journal/log-back')
    case.equal('详情退出后活动布局恢复列表', bool(_nodes(case, key=entry_key)), True)

    case.click('journal/search')
    _key(case, 258)
    _key(case, 258, 1)
    case.equal('Tab 与 Shift+Tab 返回搜索字段', _node(case, {'key':'journal/search'})['focused'], True)
    case.click('journal/tab/log')
    before = _node(case, {'key':'journal/search'})['value']
    case.action('client', 'Probe.text("z")')
    case.equal('离焦搜索不接收普通字符', _node(case, {'key':'journal/search'})['value'], before)

    pressed = case.action('client', 'Probe.press("journal/tab/archaeology")')
    case.equal('书签按下等待配对释放', bool(_nodes(case, key=entry_key)), True)
    case.resize(640, 480)
    case.stable_layout()
    case.action('client', f'Probe.pointer("release",{json.dumps(pressed)})')
    case.equal('resize 后旧按压释放不切页', bool(_nodes(case, key=entry_key)), True)
    case.resize(1100, 720)

    case.click('journal/log-clear-table')
    case.equal('模态接管实际成员布局', bool(_nodes(case, key='journal/tab/log')), False)
    case.action('client', 'Probe.text("z")')
    _key(case, 256)
    case.equal('关闭模态恢复根成员', bool(_nodes(case, key='journal/tab/log')), True)
    case.equal('取消模态不改变日志', case.server.evaluate(f'Probe.journal({json.dumps(table)}).logs'), taken['logs'])
    case.equal('模态输入不修改底层搜索', _node(case, {'key':'journal/search'})['value'], before)

    case.click('journal/tab/scenario')
    case.screenshot('scenario-member')
    case.click('journal/tab/archaeology')
    keys = [node['key'] for node in case.stable_layout()['nodes'] if node['key']]
    case.equal('当前成员布局业务 key 唯一', len(keys) == len(set(keys)), True)
    case.screenshot('archaeology-member')
    case.click('journal/tab/log')


RETENTION_LIMIT = Check('retention-limit', '提交到界面的固定保留上限', '服务端保留配置')


@probe(
    'ui-form-bodies', purpose='正文输入与保存', order=14,
    surface='gui',
    required=(RETENTION_LIMIT,),
    needs=replace(JOURNAL_UI, modules=(ScriptModule('client', 'scripts/ui_scenarios.js'),)),
    suites=('journal-ui',),
)
def ui_form_bodies(case):
    table = SCAN_TABLE
    ensure_scanned_table(case, table)
    select_probe_table(case, table)
    retention = 'screen.unsuspiciousblock.archaeology_journal.log_retention.'
    case.action('client', 'Probe.guiScale(2)')
    case.resize(1100, 720)
    open_log_list(case)
    case.click(_control(case, retention+'open_tooltip'))
    fields = _nodes(case, kind='TEXT_INPUT')
    case.equal('保留页装配真实数字字段', len(fields), 2)
    first = dict(kind='TEXT_INPUT', name=_label(case, retention+'limit_label'))
    case.click(first)
    case.action('client', 'Probe.replaceText("42x")')
    case.equal('数字过滤拒绝非数字字符', bool(_nodes(case, kind='TEXT_INPUT', value='42')), True)
    case.resize(640, 480)
    second = dict(kind='TEXT_INPUT', name=_label(case, retention+'keep_recent_label'))
    prune = _control(case, retention+'prune_now')
    case.equal('窄窗动作需要正文揭示', _fully_visible(_node(case, prune)), False)
    current = _tab_to(case, prune)
    case.equal('Tab 自动揭示正文外动作', _fully_visible(current), True)
    case.screenshot('retention-narrow')
    case.resize(1100, 720)
    case.click(first)
    with case.step(RETENTION_LIMIT):
        case.action('client', 'Probe.replaceText("2")')
        case.click(_control(case, retention+'apply_limit'))
    limit_query = f'Probe.journal({json.dumps(table)}).history.retentionLimit'
    case.await_check(RETENTION_LIMIT, lambda: case.server.evaluate(limit_query), 2)
    case.click(_control(case, 'gui.done'))
    wait_for(lambda: case.client.evaluate('Probe.screenName()'),
             lambda name: bool(name and name.endswith('ArchaeologyJournalScreen')), timeout=20)
    case.click(_control(case, retention+'open_tooltip'))
    case.click(first)
    case.action('client', 'Probe.replaceText("0")')
    case.click(_control(case, retention+'apply_limit'))
    case.equal('自动保留下限拒绝零', case.stable_layout()['screen'].endswith('JournalLogRetentionScreen'), True)
    case.equal('非法提交保持服务端保留值', case.server.evaluate(limit_query), 2)
    # 一次性裁剪零合法，测试只清理隔离玩家的本表日志。
    case.click(second)
    case.action('client', 'Probe.replaceText("0")')
    case.click(_control(case, retention+'prune_now'))
    case.expect('一次性裁剪允许零并清空本表日志', lambda: case.server.evaluate(f'Probe.journal({json.dumps(table)}).logs'), lambda value: value == [], expected=[])
    case.click(_control(case, 'gui.done'))
    wait_for(lambda: case.client.evaluate('Probe.screenName()'),
             lambda name: bool(name and name.endswith('ArchaeologyJournalScreen')), timeout=20)

    case.action('server', 'Probe.command("op UsbProbe")')
    prefix = 'screen.unsuspiciousblock.loot_table_management.'
    case.click('journal/management')
    search = dict(kind='TEXT_INPUT', name=_label(case, prefix+'search'))
    case.click(search)
    case.action('client', 'Probe.replaceText("usb_probe")')
    wait_for(lambda: case.client.evaluate('Probe.layout()'), lambda value: any(node['key'] == table for node in value['nodes']))
    case.click(table)
    case.equal('管理列表直接输出 LIST', _node(case, {'key':'management/tables'})['kind'], 'LIST')
    case.click(_control(case, prefix+'edit_names'))
    name_label = _label(case, prefix+'localized_name')
    wait_for(lambda: case.client.evaluate('Probe.layout()'),
             lambda layout: any(node['kind'] == 'TEXT_INPUT' and node['name'] == name_label for node in layout['nodes']),
             timeout=20)
    name = dict(kind='TEXT_INPUT', name=name_label)
    language = dict(kind='TEXT_INPUT', name=_label(case, prefix+'language'))
    _tab_to(case, name)
    case.action('client', 'Probe.replaceText("Probe draft EN")')
    _tab_to(case, language)
    case.action('client', 'Probe.replaceText("zh_cn")')
    _tab_to(case, name)
    case.action('client', 'Probe.replaceText("Probe draft ZH")')
    _tab_to(case, language)
    case.action('client', 'Probe.replaceText("en_us")')
    case.equal('语言切换保留复合名称草稿', _node(case, name)['value'], 'Probe draft EN')
    case.resize(640, 480)
    field = _tab_to(case, name)
    case.equal('管理详情 Tab reveal', _fully_visible(field), True)
    case.equal('管理详情 resize 保留草稿', field['value'], 'Probe draft EN')
    case.screenshot('management-narrow')
    choose = _control(case, prefix+'choose_language')
    _tab_to(case, choose)
    _key(case, 257)
    case.equal('语言模态贡献真实列表', bool(_nodes(case, key='management/languages')), True)
    case.equal('语言模态遮蔽管理列表', bool(_nodes(case, key='management/tables')), False)
    layout = case.stable_layout()
    modal_nodes = [node for node in layout['nodes'] if node['kind'] == 'MODAL']
    control_nodes = [node for node in layout['nodes'] if node['kind'] == 'CONTROL']
    case.equal('语言模态节点存在且按钮非空', bool(modal_nodes) and bool(control_nodes), True)
    case.equal('窄窗模态与按钮保持屏内可达', all(
        node['x'] >= 0 and node['y'] >= 0
        and node['x'] + node['width'] <= layout['width']
        and node['y'] + node['height'] <= layout['height']
        for node in (*modal_nodes, *control_nodes)), True)
    case.screenshot('language-modal')
    _key(case, 256)
    case.equal('退出语言模态恢复管理列表', bool(_nodes(case, key='management/tables')), True)
    case.resize(1100, 720)
    case.click(_control(case, prefix+'show_tracking'))
    case.click(_control(case, 'gui.back'))
    case.equal('未保存名称草稿触发离开确认', bool(_nodes(case, kind='MODAL')), True)
    case.click(_control(case, 'unsuspiciousblock.config.loot_tracking.discard'))
    wait_for(lambda: case.client.evaluate('Probe.screenName()'),
             lambda name: bool(name and name.endswith('ArchaeologyJournalScreen')), timeout=20)

    # 通过模组正式注册的 IConfigScreenFactory 进入配置入口页，再点击 COMMON 配置进入编辑器。
    opened = case.action('client', 'Probe.openConfiguration()')
    original = opened['values']
    case.equal('经 IConfigScreenFactory 打开配置入口页',
               case.stable_layout()['screen'].endswith('NeoForgeConfigScreen'), True)
    config_list = _node(case, {'kind': 'LIST'})
    click_y = config_list['clip']['y'] + 17
    click_x = config_list['clip']['x'] + config_list['clip']['width'] / 2
    case.action('client', f'(Probe.pointer("press", {{"x": {click_x}, "y": {click_y}}}), Probe.pointer("release", {{"x": {click_x}, "y": {click_y}}}))')
    case.expect('激活 COMMON 配置进入编辑器', lambda: case.client.evaluate('Probe.screenName()'),
                lambda screen: bool(screen and screen.endswith('NeoForgeConfigEditor')),
                expected='NeoForgeConfigEditor')
    config_key = 'spirit_cat.fire_resistance_duration_ticks'
    selector = dict(kind='TEXT_INPUT', name=opened['labels'][config_key])
    expected_default = opened['defaults'][config_key]
    _tab_to(case, selector)
    case.action('client', 'Probe.replaceText("invalid")')
    case.click(_control(case, 'unsuspiciousblock.config.save'))
    case.equal('配置保存校验失败保留页面与草稿', _node(case, selector)['value'], 'invalid')
    case.equal('配置校验失败保持实际配置', case.client.evaluate('Probe.configurationValues()'), original)
    case.resize(640, 480)
    field = _tab_to(case, selector)
    case.equal('窄窗配置 Tab reveal', _fully_visible(field), True)
    case.equal('配置 resize 保留无效草稿', field['value'], 'invalid')
    case.screenshot('configuration-validation')
    case.click(_control(case, 'unsuspiciousblock.config.reset'))
    case.equal('重置恢复 spec 声明默认值', _node(case, selector)['value'], expected_default)
    case.equal('重置只修改草稿', case.client.evaluate('Probe.configurationValues()'), original)
    case.click(_control(case, 'gui.cancel'))
    case.equal('取消不保存配置', case.client.evaluate('Probe.configurationValues()'), original)
    case.equal('配置编辑取消返回配置入口页', case.stable_layout()['screen'].endswith('NeoForgeConfigScreen'), True)
    case.click(_control(case, 'gui.done'))
    case.equal('配置入口完成返回父页面', case.stable_layout()['screen'].endswith('ArchaeologyJournalScreen'), True)
    case.resize(1100, 720)

SCENARIO_PREFIX = 'screen.unsuspiciousblock.archaeology_journal.simulation.'


def _rect_intersection(first, second):
    left = max(first['x'], second['x'])
    top = max(first['y'], second['y'])
    right = min(first['x'] + first['width'], second['x'] + second['width'])
    bottom = min(first['y'] + first['height'], second['y'] + second['height'])
    if right <= left or bottom <= top:
        return None
    return {'x': left, 'y': top, 'width': right - left, 'height': bottom - top}


def _center(node):
    clip = node['clip']
    return clip['x'] + clip['width'] / 2.0, clip['y'] + clip['height'] / 2.0


def _descendants(layout, index):
    nodes = layout['nodes']
    base = nodes[index]['depth']
    return [(i, node) for i, node in enumerate(nodes) if i > index and node['depth'] > base]


def _rotation_matches(actual, visual):
    if len(actual) != len(visual) or sorted(actual) != sorted(visual):
        return False
    if not visual:
        return True
    start = actual.index(visual[0])
    return actual[start:] + actual[:start] == visual


def _field_order(sequence, field, wanted):
    wanted = set(wanted)
    order = []
    for focused in sequence:
        for node in focused:
            token = node[field]
            if token in wanted:
                if token in order:
                    continue
                order.append(token)
    return order


def _node_by_key(layout, key):
    matches = [node for node in layout['nodes'] if node['key'] == key]
    if len(matches) != 1:
        raise AssertionError(f'布局节点不唯一: {key} -> {len(matches)}')
    return matches[0]


def _visible_controls(layout, names, enabled_only=True):
    wanted = set(names)
    found = {}
    for node in layout['nodes']:
        if node['kind'] == 'CONTROL' and node['visible'] and node['clip']['width'] > 0 and node['clip']['height'] > 0:
            if enabled_only and not node['enabled']:
                continue
            if node['name'] in wanted:
                found[node['name']] = node
    return found


def _visual_order(nodes):
    return [node['key'] if node['key'] else node['name']
            for node in sorted(nodes, key=lambda node: (node['y'], node['x']))]


def _click_row_label(case, label, mod=None):
    point = case.client.evaluate(
        f'Probe.uiRevealRow({json.dumps(label)}, {json.dumps(mod)})')
    case.action('client', f'Probe.uiClickAt({point["x"]}, {point["y"]})')
    return point


def _widen_scenario_selection(case, table):
    before = case.client.evaluate(f'Probe.uiScenarioSnapshot({json.dumps(table)})')
    if not before:
        return before
    touched = []
    for group in before.get('activeGroups') or []:
        candidate = next((option for option in group.get('options', [])
                          if not option.get('selected') and not option.get('disabled')), None)
        if candidate is None:
            continue
        try:
            _click_row_label(case, candidate['label'])
        except (AssertionError, ProbeError):
            continue
        current = wait_for(lambda: case.client.evaluate(f'Probe.uiScenarioSnapshot({json.dumps(table)})'),
                           lambda value: value and value['input'] != before['input'], timeout=20)
        touched.append(candidate['label'])
        before = current
        if len(touched) >= 3:
            break
    labels = before.get('conditionLabels') or {}
    enabled = set(before.get('conditions') or [])
    for condition_id, label in labels.items():
        if condition_id in enabled:
            continue
        try:
            _click_row_label(case, label)
        except (AssertionError, ProbeError):
            continue
        current = case.client.evaluate(f'Probe.uiScenarioSnapshot({json.dumps(table)})')
        if current and current['input'] != before['input']:
            touched.append(label)
            before = current
        if len(touched) >= 5:
            break
    return {'snapshot': before, 'touched': touched}


LIGHTBOX_SNAPSHOT = Check('lightbox-snapshot', '灯箱布局快照转发内容节点并叠加视口裁剪', '活动 Screen 布局节点')
LIGHTBOX_TARGET_GATE = Check('lightbox-target-gate', '灯箱内重叠热点、滚动条、空白区与上层浮层遮挡的目标判定', 'Screen.isLayoutTarget 与只读命中')
READONLY_NO_SIDE_EFFECTS = Check('readonly-no-side-effects', '只读命中、网格批量与 JEI 悬停读取不改动界面状态', '读取前后布局与控件状态')
DYNAMIC_TAB_ORDER = Check('dynamic-tab-order', '推荐浮层与场景栏动态按钮的 Tab/Shift+Tab 顺序与视觉顺序一致', '键盘焦点序列与控件几何')
COMPOUND_FORM_REVEAL = Check('compound-form-reveal', '复合表单键盘滚入子控件并保持页脚固定', 'UiFormBody 控件布局')
STYLED_ELLIPSIS_TOOLTIP = Check('styled-ellipsis-tooltip', '场景摘要省略时保留完整文案与完整提示', '场景栏控件布局与富提示')


@probe(
    'ui-evolution', purpose='0.2.0 灯箱命中、只读查询、动态导航、复合滚入与省略提示', order=15,
    surface='gui',
    required=(
        LIGHTBOX_SNAPSHOT,
        LIGHTBOX_TARGET_GATE,
        READONLY_NO_SIDE_EFFECTS,
        DYNAMIC_TAB_ORDER,
        COMPOUND_FORM_REVEAL,
        STYLED_ELLIPSIS_TOOLTIP,
    ),
    needs=LaunchNeeds(
        WITH_CLIENT, fixture_files(UI_EVOLUTION),
        modules=(
            ScriptModule('client', 'scripts/ui_evolution.js'),
            ScriptModule('client', 'scripts/ui_scenarios.js'),
        ),
    ),
    suites=('journal-ui',),
)
def ui_evolution(case):
    table = UI_EVOLUTION_TABLE
    case.action('client', 'Probe.guiScale(2)')
    ensure_discovered_table(case, table)
    case.resize(1100, 720)
    select_probe_table(case, table)
    case.click('journal/tab/archaeology')

    def ready_grid(layout):
        return (any(node['key'].startswith('item:') and node['visible'] and node['clip']['width'] > 0
                    for node in layout['nodes'])
                and any(node['key'] == 'journal/scenario/scene' and node['visible'] for node in layout['nodes']))

    def scene_bar(layout):
        return [node for node in layout['nodes']
                if node['key'].startswith('journal/scenario/') and node['visible']
                and node['enabled'] and node['clip']['width'] > 0 and node['clip']['height'] > 0]

    def collect_scene_order():
        current = case.client.evaluate('Probe.layout()')
        bars = scene_bar(current)
        with case.step(DYNAMIC_TAB_ORDER):
            forward = case.action('client', 'Probe.uiTabSequence(90, 0)')
            backward = case.action('client', 'Probe.uiTabSequence(90, 1)')
        visual = _visual_order(bars)
        return current, bars, visual, _field_order(forward, 'key', visual), _field_order(backward, 'key', visual)

    layout = wait_for(lambda: case.client.evaluate('Probe.layout()'), ready_grid, timeout=60)
    grid_cells = case.client.evaluate('Probe.uiGridCells()')
    case.equal('已就绪网格存在活动单元格', bool(grid_cells and grid_cells['cells']), True)
    item_nodes = [node for node in layout['nodes']
                  if node['key'].startswith('item:') and node['visible'] and node['clip']['width'] > 0]
    item_point = _center(item_nodes[0]) if item_nodes else (grid_cells['cells'][0]['x'], grid_cells['cells'][0]['y'])
    scene_node = next(node for node in layout['nodes'] if node['key'] == 'journal/scenario/scene')
    case.record['evolutionGrid'] = {
        'keys': [node['key'] for node in layout['nodes']
                 if node['key'].startswith(('item:', 'recommend:', 'journal/scenario/'))],
        'itemPoint': item_point, 'scene': scene_node}

    hover_before = case.client.evaluate(f'Probe.uiHoveredItem({item_point[0]}, {item_point[1]})')
    with case.step(READONLY_NO_SIDE_EFFECTS):
        burst = case.action('client',
                            f'Probe.uiReadOnlyBurst({item_point[0]}, {item_point[1]}, "journal/scenario/scene", 0)')
    case.record['readonlyBurst'] = burst
    case.equal('只读命中与批量读取前后状态一致',
               (burst['sameMidAfter'], burst['before']['hash'] == burst['after']['hash']), (True, True))
    case.equal('JEI 悬停返回实际网格物品', hover_before.get('present'), True)
    case.equal('批量读取覆盖活动网格槽位', bool(burst.get('batch') and burst['batch'] > 0), True)

    # 防抖搜索：键入后阻塞超过防抖窗口再只读，不应因只读查询而提前提交。
    case.click({'key': 'journal/search'})
    with case.step(READONLY_NO_SIDE_EFFECTS):
        debounce = case.action(
            'client',
            f'(function() {{ Probe.replaceText("zzzz-no-match"); '
            f'var result = Probe.uiReadOnlyBurst({item_point[0]}, {item_point[1]}, "journal/scenario/scene", 260); '
            f'Probe.replaceText("@usb_probe"); return result; }})()')
    case.record['readonlyDebounce'] = debounce
    case.equal('只读查询不触发防抖搜索提交',
               (debounce['sameBeforeMid'], debounce['sameMidAfter']), (True, True))

    wait_for(lambda: case.client.evaluate('Probe.layout()'),
             lambda value: any(node['key'] == 'journal/scenario/scene' and node['visible'] and node['enabled']
                               and node['clip']['width'] > 0 for node in value['nodes']), timeout=30)
    initial_scene = collect_scene_order()
    case.equal('初始场景栏存在可聚焦控件', bool(initial_scene[2]), True)
    case.record['sceneBarInitial'] = {
        'keys': initial_scene[2], 'forward': initial_scene[3], 'backward': initial_scene[4]}
    case.equal('初始场景栏 Tab 顺序与视觉一致',
               (_rotation_matches(initial_scene[3], initial_scene[2]),
                _rotation_matches(initial_scene[4], list(reversed(initial_scene[2])))), (True, True))

    # 场景灯箱与推荐浮层。
    case.click('journal/tab/scenario')
    heading = _label(case, SCENARIO_PREFIX + 'conditions.heading')
    wait_for(lambda: case.client.evaluate('Probe.layout()'),
             lambda value: any(node['text'] == heading for node in value['nodes']), timeout=30)
    case.resize(1000, 600)
    expand_label = _label(case, SCENARIO_PREFIX + 'frame.expand')
    with case.step(LIGHTBOX_SNAPSHOT, LIGHTBOX_TARGET_GATE):
        case.click({'kind': 'CONTROL', 'name': expand_label})

    def lightbox_ready(layout_value):
        nodes = layout_value['nodes']
        modal = next((i for i, node in enumerate(nodes)
                      if node['kind'] == 'MODAL' and node['visible']), None)
        if modal is None:
            return False
        frame = next((node for node in nodes if node['parent'] == modal and node['kind'] == 'FRAME'), None)
        return frame is not None and any(node['depth'] > frame['depth'] for node in nodes)

    lightbox = wait_for(lambda: case.client.evaluate('Probe.layout()'), lightbox_ready, timeout=45)
    nodes = lightbox['nodes']
    modal_index = next(i for i, node in enumerate(nodes) if node['kind'] == 'MODAL' and node['visible'])
    viewport_index = next(i for i, node in enumerate(nodes)
                          if node['parent'] == modal_index and node['kind'] == 'FRAME')
    viewport = nodes[viewport_index]
    content_nodes = _descendants(lightbox, viewport_index)
    action_nodes = [(i, node) for i, node in content_nodes
                    if node['key'].startswith('lightbox/') and node['hasTarget']
                    and node['visible'] and node['clip']['width'] > 0 and node['clip']['height'] > 0]
    action_keys = [node['key'] for _, node in action_nodes]
    case.equal('灯箱视口快照包含内容节点', len(content_nodes) > 0 and len(action_nodes) > 0, True)
    clipped_ok = all(
        node['clip']['x'] >= viewport['clip']['x'] - 0.01
        and node['clip']['y'] >= viewport['clip']['y'] - 0.01
        and node['clip']['x'] + node['clip']['width'] <= viewport['clip']['x'] + viewport['clip']['width'] + 0.01
        and node['clip']['y'] + node['clip']['height'] <= viewport['clip']['y'] + viewport['clip']['height'] + 0.01
        for _, node in content_nodes if node['clip']['width'] > 0 and node['clip']['height'] > 0)
    case.equal('灯箱内容节点裁剪在视口内', clipped_ok, True)

    # 推荐浮层：点击灯箱内阻塞分支的求解按钮，并在同一客户端求值内记录等待态。
    card_actions = [node for node in nodes
                    if node['key'].startswith('lightbox/card_action_') and node['visible']
                    and node['clip']['width'] > 0 and node['clip']['height'] > 0]
    case.record['lightboxActionKeys'] = action_keys
    if not card_actions:
        raise AssertionError(f'场景灯箱内缺少阻塞分支求解热点: {action_keys}')
    recommend_x, recommend_y = _center(card_actions[0])
    with case.step(DYNAMIC_TAB_ORDER, READONLY_NO_SIDE_EFFECTS):
        pending_view = case.action(
            'client',
            f'(function() {{ Probe.uiClickAt({recommend_x}, {recommend_y}); '
            f'var pending = Probe.layout(); var hovered = Probe.uiHoveredItem({item_point[0]}, {item_point[1]}); '
            f'var forward = Probe.uiTabSequence(12, 0); var backward = Probe.uiTabSequence(12, 1); '
            f'return {{pending: pending, hovered: hovered, forward: forward, backward: backward}}; }})()')
    retry_label = _label(case, SCENARIO_PREFIX + 'recommend.retry')
    cancel_label = _label(case, 'gui.cancel')
    apply_label = _label(case, SCENARIO_PREFIX + 'recommend.apply_calculate')
    save_label = _label(case, SCENARIO_PREFIX + 'params.apply_only')
    pending_all = _visible_controls(pending_view['pending'], [retry_label, cancel_label], enabled_only=False)
    pending_controls = _visible_controls(pending_view['pending'], [retry_label, cancel_label])
    pending_visual = _visual_order(list(pending_controls.values()))
    pending_forward = _field_order(pending_view['forward'], 'name', pending_visual)
    pending_backward = _field_order(pending_view['backward'], 'name', pending_visual)
    case.record['recommendPending'] = {
        'controls': sorted(pending_all),
        'retryEnabled': pending_all.get(retry_label, {}).get('enabled'),
        'visual': pending_visual, 'forward': pending_view['forward'], 'backward': pending_view['backward'],
        'hovered': pending_view['hovered']}
    case.equal('推荐浮层等待态暴露重试与取消且重试禁用',
               (sorted(pending_all), pending_all.get(retry_label, {}).get('enabled'), cancel_label in pending_controls),
               (sorted([retry_label, cancel_label]), False, True))
    case.equal('推荐浮层等待态 Tab 顺序与视觉一致',
               (_rotation_matches(pending_forward, pending_visual),
                _rotation_matches(pending_backward, list(reversed(pending_visual)))), (True, True))
    case.equal('推荐浮层打开时 JEI 悬停读取无底层物品', pending_view['hovered'].get('present'), False)

    def ready_overlay(layout_value):
        return len(_visible_controls(layout_value, [apply_label, save_label, cancel_label])) == 3

    ready_layout = wait_for(lambda: case.client.evaluate('Probe.layout()'), ready_overlay, timeout=60)
    with case.step(DYNAMIC_TAB_ORDER):
        ready_forward = case.action('client', 'Probe.uiTabSequence(12, 0)')
        ready_backward = case.action('client', 'Probe.uiTabSequence(12, 1)')
    ready_controls = _visible_controls(ready_layout, [apply_label, save_label, cancel_label])
    ready_visual = _visual_order(list(ready_controls.values()))
    ready_fwd = _field_order(ready_forward, 'name', ready_visual)
    ready_back = _field_order(ready_backward, 'name', ready_visual)
    case.record['recommendReady'] = {'visual': ready_visual, 'forward': ready_forward,
                                     'backward': ready_backward}
    case.equal('推荐浮层就绪态 Tab 顺序与视觉一致',
               (_rotation_matches(ready_fwd, ready_visual),
                _rotation_matches(ready_back, list(reversed(ready_visual)))), (True, True))
    case.click({'kind': 'CONTROL', 'name': cancel_label})
    wait_for(lambda: case.client.evaluate('Probe.layout()'),
             lambda value: any(node['key'] == 'lightbox/sb_params' for node in value['nodes']), timeout=30)

    # 灯箱重叠热点、滚动条、空白区与展示热点。
    overlap_layout = case.client.evaluate('Probe.layout()')
    params_node = next(node for node in overlap_layout['nodes']
                       if node['key'] == 'lightbox/sb_params' and node['clip']['width'] > 0)
    params_x, params_y = _center(params_node)
    params_hit = case.action('client', f'Probe.uiHitInfo({params_x}, {params_y})')
    case.equal('可操作热点真实命中归入叶子目标',
               case.client.evaluate(f'Probe.uiTargetAt("lightbox/sb_params", {params_x}, {params_y})'), True)
    case.equal('可操作热点归属链含叶子目标',
               (params_hit.get('hasFocus'), any('BoardTarget' in kind for kind in params_hit.get('kinds', []))),
               (True, True))

    nodes = overlap_layout['nodes']
    modal_index = next(i for i, node in enumerate(nodes) if node['kind'] == 'MODAL' and node['visible'])
    viewport_index = next(i for i, node in enumerate(nodes)
                          if node['parent'] == modal_index and node['kind'] == 'FRAME')
    viewport = nodes[viewport_index]
    content_nodes = _descendants(overlap_layout, viewport_index)
    action_nodes = [(i, node) for i, node in content_nodes
                    if node['key'].startswith('lightbox/') and node['hasTarget']
                    and node['visible'] and node['clip']['width'] > 0 and node['clip']['height'] > 0]
    action_keys = [node['key'] for _, node in action_nodes]
    overflow = max((node['y'] + node['height'] for _, node in content_nodes
                    if node['kind'] != 'FRAME' and node['height'] > 0), default=0) > viewport['clip']['y'] + viewport['clip']['height'] + 1
    scrollbar_x = viewport['clip']['x'] + viewport['clip']['width'] - 4
    scrollbar_y = viewport['clip']['y'] + viewport['clip']['height'] / 2
    scroll_hit = case.action('client', f'Probe.uiHitInfo({scrollbar_x}, {scrollbar_y})')
    scroll_targets = case.action(
        'client', f'Probe.uiAnyTargetAt({json.dumps(action_keys)}, {scrollbar_x}, {scrollbar_y})')
    blank = case.client.evaluate(f'Probe.uiFindBlank({viewport_index})')
    blank_hit = case.action('client', f'Probe.uiHitInfo({blank["x"]}, {blank["y"]})') if blank else None
    blank_targets = case.action(
        'client', f'Probe.uiAnyTargetAt({json.dumps(action_keys)}, {blank["x"]}, {blank["y"]})') if blank else None
    display_node = next((node for _, node in content_nodes
                         if node['kind'] == 'ROW' and not node['key'] and not node['hasTarget']
                         and node['visible'] and node['clip']['width'] > 0 and node['clip']['height'] > 0), None)
    display_x, display_y = _center(display_node) if display_node else (None, None)
    display_hit = case.action('client', f'Probe.uiHitInfo({display_x}, {display_y})') if display_node else None
    display_targets = case.action(
        'client', f'Probe.uiAnyTargetAt({json.dumps(action_keys)}, {display_x}, {display_y})') if display_node else None

    overlap_record = None
    topmost_result = None
    for first in range(len(action_nodes)):
        for second in range(first + 1, len(action_nodes)):
            lower = action_nodes[first][1]
            upper = action_nodes[second][1]
            shared = _rect_intersection(lower['clip'], upper['clip'])
            if not shared:
                continue
            ox = shared['x'] + shared['width'] / 2.0
            oy = shared['y'] + shared['height'] / 2.0
            upper_hit = case.client.evaluate(f'Probe.uiTargetAt({json.dumps(upper["key"])}, {ox}, {oy})')
            lower_hit = case.client.evaluate(f'Probe.uiTargetAt({json.dumps(lower["key"])}, {ox}, {oy})')
            overlap_record = {'kind': 'action-overlap', 'upper': upper['key'], 'lower': lower['key'],
                              'point': [ox, oy], 'upperHit': upper_hit, 'lowerHit': lower_hit}
            topmost_result = [upper_hit, not lower_hit]
            break
        if overlap_record is not None:
            break

    if overlap_record is None and overflow:
        focus = case.action('client', 'Probe.uiFocusAction(30)')
        start_x = next(node for node in nodes if node['key'] == 'lightbox/sb_params')['x']
        for attempt in range(6):
            case.action('client', 'Probe.key(263,0)')
            panned = case.stable_layout()
            pnodes = panned['nodes']
            p_modal = next(i for i, node in enumerate(pnodes) if node['kind'] == 'MODAL' and node['visible'])
            p_view_index = next(i for i, node in enumerate(pnodes)
                                if node['parent'] == p_modal and node['kind'] == 'FRAME')
            p_view = pnodes[p_view_index]
            strip = {'x': p_view['clip']['x'] + p_view['clip']['width'] - 6,
                     'y': p_view['clip']['y'] + 2, 'width': 4, 'height': p_view['clip']['height'] - 4}
            p_actions = [(i, node) for i, node in _descendants(panned, p_view_index)
                         if node['key'].startswith('lightbox/') and node['hasTarget']
                         and node['visible'] and node['clip']['width'] > 0 and node['clip']['height'] > 0]
            for _, node in p_actions:
                shared = _rect_intersection(node['clip'], strip)
                if not shared or shared['width'] <= 0 or shared['height'] <= 0:
                    continue
                ox = shared['x'] + shared['width'] / 2.0
                oy = shared['y'] + shared['height'] / 2.0
                hit = case.action('client', f'Probe.uiHitInfo({ox}, {oy})')
                target = case.client.evaluate(f'Probe.uiTargetAt({json.dumps(node["key"])}, {ox}, {oy})')
                moved_to = next((n['x'] for n in pnodes if n['key'] == 'lightbox/sb_params'), None)
                overlap_record = {'kind': 'scrollbar-over-action', 'upper': 'scrollbar', 'lower': node['key'],
                                  'point': [ox, oy], 'hitFocus': hit.get('hasFocus'), 'lowerTarget': target,
                                  'focus': focus, 'panStartX': start_x, 'panEndX': moved_to}
                topmost_result = [not hit.get('hasFocus'), not target]
                break
            if overlap_record is not None:
                break
        if overlap_record is not None:
            latest = case.stable_layout()
            nodes = latest['nodes']
            modal_index = next(i for i, node in enumerate(nodes) if node['kind'] == 'MODAL' and node['visible'])
            viewport_index = next(i for i, node in enumerate(nodes)
                                  if node['parent'] == modal_index and node['kind'] == 'FRAME')
            viewport = nodes[viewport_index]
            content_nodes = _descendants(latest, viewport_index)
            action_nodes = [(i, node) for i, node in content_nodes
                            if node['key'].startswith('lightbox/') and node['hasTarget']
                            and node['visible'] and node['clip']['width'] > 0 and node['clip']['height'] > 0]
            action_keys = [node['key'] for _, node in action_nodes]
            params_node = next(node for node in nodes
                               if node['key'] == 'lightbox/sb_params' and node['clip']['width'] > 0)
            params_x, params_y = _center(params_node)
    case.record['lightboxGates'] = {
        'overflow': overflow, 'scrollbar': scroll_hit, 'scrollTargets': scroll_targets,
        'blank': blank, 'blankHit': blank_hit, 'blankTargets': blank_targets,
        'display': display_node, 'displayHit': display_hit, 'displayTargets': display_targets,
        'overlap': overlap_record, 'topmost': topmost_result}

    # 参数覆盖层遮挡灯箱热点。
    with case.step(LIGHTBOX_TARGET_GATE):
        case.action('client', f'Probe.uiClickAt({params_x}, {params_y})')
        wait_for(lambda: case.client.evaluate('Probe.layout()'),
                 lambda value: not any(node['key'].startswith('lightbox/') for node in value['nodes']), timeout=20)
        occluded = case.client.evaluate(f'Probe.uiTargetAt("lightbox/sb_params", {params_x}, {params_y})')
        occluded_targets = case.action(
            'client', f'Probe.uiAnyTargetAt({json.dumps(action_keys)}, {params_x}, {params_y})')
        case.action('client', 'Probe.key(256,0)')
    wait_for(lambda: case.client.evaluate('Probe.layout()'),
             lambda value: any(node['key'] == 'lightbox/sb_params' for node in value['nodes']), timeout=20)
    restored_target = case.client.evaluate(f'Probe.uiTargetAt("lightbox/sb_params", {params_x}, {params_y})')
    case.check(LIGHTBOX_TARGET_GATE, {
        'topmost': topmost_result,
        'overflows': bool(overflow),
        'scrollbarBoardOnly': scroll_hit.get('owners', 0) >= 1 and not scroll_hit.get('hasFocus'),
        'scrollbarNoTarget': scroll_targets == [],
        'blankBoardOnly': blank_hit is not None and blank_hit.get('owners', 0) >= 1 and not blank_hit.get('hasFocus'),
        'blankNoTarget': blank_targets == [],
        'displayNoTarget': display_node is not None and not display_node['hasTarget']
                           and display_hit is not None and not display_hit.get('hasFocus')
                           and display_targets == [],
        'occluded': occluded is False and occluded_targets == [],
        'restored': restored_target is True,
    }, {'topmost': [True, True], 'overflows': True, 'scrollbarBoardOnly': True, 'scrollbarNoTarget': True,
        'blankBoardOnly': True, 'blankNoTarget': True, 'displayNoTarget': True,
        'occluded': True, 'restored': True},
        observation={'viewport': viewport, 'blank': blank, 'display': display_node})
    case.check(LIGHTBOX_SNAPSHOT, {
        'contentNodes': len(content_nodes) > 0,
        'actionNodes': len(action_nodes) > 0,
        'clippedToViewport': clipped_ok,
        'displayOnly': display_node is not None and not display_node['hasTarget'],
    }, {'contentNodes': True, 'actionNodes': True, 'clippedToViewport': True, 'displayOnly': True},
        observation={'viewport': viewport, 'actionKeys': action_keys})

    # 关闭灯箱回到场景页，修改选择以触发场景栏按钮变化与摘要省略。
    case.action('client', 'Probe.key(256,0)')
    wait_for(lambda: case.client.evaluate('Probe.layout()'),
             lambda value: not any(node['kind'] == 'MODAL' for node in value['nodes']), timeout=20)
    with case.step(STYLED_ELLIPSIS_TOOLTIP):
        modified = _widen_scenario_selection(case, table)
        case.record['scenarioSelection'] = modified
        case.click('journal/tab/archaeology')
    wait_for(lambda: case.client.evaluate('Probe.layout()'), ready_grid, timeout=60)
    changed_scene = collect_scene_order()
    case.record['sceneBarChanged'] = {
        'keys': changed_scene[2], 'forward': changed_scene[3], 'backward': changed_scene[4]}
    case.equal('条件变化后场景栏 Tab 顺序与视觉一致',
               (_rotation_matches(changed_scene[3], changed_scene[2]),
                _rotation_matches(changed_scene[4], list(reversed(changed_scene[2])))), (True, True))
    case.equal('场景栏条件按钮随状态变化', changed_scene[2] != initial_scene[2], True)

    scene = next(node for node in changed_scene[0]['nodes'] if node['key'] == 'journal/scenario/scene')
    scene_x, scene_y = _center(scene)
    tooltip = case.client.evaluate(f'Probe.uiTooltipAt({scene_x}, {scene_y})')
    for _ in range(2):
        if scene['clipped'] and scene['textWidth'] > scene['textBudget'] >= 0:
            break
        case.click('journal/tab/scenario')
        wait_for(lambda: case.client.evaluate('Probe.layout()'),
                 lambda value: any(node['text'] == heading for node in value['nodes']), timeout=30)
        with case.step(STYLED_ELLIPSIS_TOOLTIP):
            _widen_scenario_selection(case, table)
            case.click('journal/tab/archaeology')
        wait_for(lambda: case.client.evaluate('Probe.layout()'), ready_grid, timeout=60)
        changed_scene = collect_scene_order()
        scene = next(node for node in changed_scene[0]['nodes'] if node['key'] == 'journal/scenario/scene')
        scene_x, scene_y = _center(scene)
        tooltip = case.client.evaluate(f'Probe.uiTooltipAt({scene_x}, {scene_y})')
    case.record['sceneSummary'] = {'node': scene, 'tooltip': tooltip}
    case.screenshot('scenario-summary-ellipsis')
    tooltip_lines = tooltip.get('textLines') or []
    full_text = scene['text']
    segments = [part.strip() for part in full_text.split('\u00b7') if part.strip()]
    tooltip_has_text = (bool(tooltip.get('hasTooltip')) and bool(segments)
                        and all(any(segment in line for line in tooltip_lines) for segment in segments))
    case.check(STYLED_ELLIPSIS_TOOLTIP, {
        'clipped': bool(scene['clipped']),
        'overBudget': scene['textWidth'] > scene['textBudget'] >= 0,
        'accessibleName': scene['name'] == full_text,
        'tooltipHasText': tooltip_has_text,
    }, {'clipped': True, 'overBudget': True, 'accessibleName': True, 'tooltipHasText': True},
        observation={'node': scene, 'tooltip': tooltip})

    # 只读未提交与卸载读取：未完成布局或移除后返回空且不触发准备。
    with case.step(READONLY_NO_SIDE_EFFECTS):
        uncommitted = case.action('client', 'Probe.uiUncommittedRead()')
        removed = case.action('client', 'Probe.uiRemovedRead()')
    case.check(READONLY_NO_SIDE_EFFECTS, {
        'burstStatePreserved': burst['sameMidAfter'] and burst['before']['hash'] == burst['after']['hash'],
        'debouncePreserved': debounce['sameBeforeMid'] and debounce['sameMidAfter'],
        'jeiHoverPresent': hover_before.get('present'),
        'overlayBlocksJei': pending_view['hovered'].get('present') is False,
        'uncommitted': uncommitted,
        'removed': removed,
    }, {'burstStatePreserved': True, 'debouncePreserved': True, 'jeiHoverPresent': True,
        'overlayBlocksJei': True,
        'uncommitted': {'committed': False, 'nodes': 0, 'hit': None, 'cellsNull': True,
                        'batchNull': True, 'hoveredEmpty': True},
        'removed': {'committed': False, 'nodes': 0, 'hit': None}},
        observation={'burst': burst, 'debounce': debounce})

    # 复合配置表单：键盘子控件滚入与页脚固定、鼠标点击半露子控件不跳位。
    case.action('server', 'Probe.command("op UsbProbe")')
    case.action('client', 'Probe.openConfiguration()')
    config_label = _label(case, 'unsuspiciousblock.config.server.open')
    case.click({'kind': 'CONTROL', 'name': config_label})
    wait_for(lambda: case.client.evaluate('Probe.screenName()'),
             lambda name: bool(name and name.endswith('LootTrackingConfigScreen')), timeout=30)
    case.resize(640, 480)
    wait_for(lambda: case.client.evaluate('Probe.layout()'),
             lambda layout_value: any(node['key'].startswith('loot-tracking/builtin/') and node['enabled']
                                      and node['visible'] for node in layout_value['nodes']),
             timeout=30)
    reset_label = _label(case, 'unsuspiciousblock.config.loot_tracking.reset_rules')
    config_cancel_label = _label(case, 'gui.cancel')
    save_label = _label(case, 'unsuspiciousblock.config.loot_tracking.apply')

    def footer_y(layout_value):
        nodes_found = _visible_controls(layout_value, [reset_label, config_cancel_label, save_label],
                                        enabled_only=False)
        return {name: (node['y'], node['height']) for name, node in nodes_found.items()}

    layout = case.stable_layout()
    footer_before = footer_y(layout)
    toggles = [node for node in layout['nodes'] if node['key'].startswith('loot-tracking/builtin/')]
    toggles.sort(key=lambda node: node['y'])
    case.record['configFormInitial'] = {
        'footer': footer_before,
        'toggles': [{k: node[k] for k in ('key', 'y', 'height', 'clip', 'visible', 'enabled')} for node in toggles]}
    if not toggles:
        raise AssertionError('缺少复合内置规则控件')

    last_key = toggles[-1]['key']
    with case.step(COMPOUND_FORM_REVEAL):
        focus_last = case.action('client', f'Probe.uiFocusUntil("key", {json.dumps(last_key)}, 160)')
    case.equal('Tab 可到达内置规则末端子控件', focus_last.get('found'), True)

    def target_visible(key):
        def accept(layout_value):
            matches = [node for node in layout_value['nodes'] if node['key'] == key]
            return bool(matches) and _fully_visible(matches[0])
        return accept

    final_layout = wait_for(lambda: case.client.evaluate('Probe.layout()'), target_visible(last_key), timeout=30)
    last_node = _node_by_key(final_layout, last_key)
    case.record['configRevealLast'] = {'node': last_node, 'focused': focus_last}
    case.equal('复合表单键盘滚入末端子控件', _fully_visible(last_node), True)
    case.equal('复合表单滚入后页脚固定', footer_y(final_layout), footer_before)
    case.screenshot('config-compound-reveal')

    middle_key = toggles[len(toggles) // 2]['key']
    with case.step(COMPOUND_FORM_REVEAL):
        focus_middle = case.action('client', f'Probe.uiFocusUntil("key", {json.dumps(middle_key)}, 160)')
    case.equal('Tab 可到达内置规则中间子控件', focus_middle.get('found'), True)
    middle_layout = wait_for(lambda: case.client.evaluate('Probe.layout()'), target_visible(middle_key), timeout=30)
    middle_node = _node_by_key(middle_layout, middle_key)
    case.equal('复合表单键盘滚入中间子控件', _fully_visible(middle_node), True)
    case.equal('复合表单中间滚入后页脚固定', footer_y(middle_layout), footer_before)

    partial = next((node for node in middle_layout['nodes']
                    if node['key'].startswith('loot-tracking/builtin/') and node['visible']
                    and 0 < node['clip']['height'] < node['height']), None)
    if partial is None:
        case.action('client', 'Probe.client().screen.mouseScrolled(160, 90, 0, -1)')
        case.stable_layout()
        middle_layout = case.client.evaluate('Probe.layout()')
        partial = next((node for node in middle_layout['nodes']
                        if node['key'].startswith('loot-tracking/builtin/') and node['visible']
                        and 0 < node['clip']['height'] < node['height']), None)
    mouse_stable = False
    if partial is not None:
        px = partial['clip']['x'] + partial['clip']['width'] / 2
        py = partial['clip']['y'] + min(partial['clip']['height'] - 1, partial['clip']['height'] / 2)
        before_geom = {node['key']: (node['x'], node['y'], node['width'], node['height'], node['clip'])
                       for node in middle_layout['nodes'] if node['key']}
        with case.step(COMPOUND_FORM_REVEAL):
            case.action('client', f'Probe.uiClickAt({px}, {py})')
        after_layout = case.stable_layout()
        after_geom = {node['key']: (node['x'], node['y'], node['width'], node['height'], node['clip'])
                      for node in after_layout['nodes'] if node['key']}
        focused = [node['key'] for node in after_layout['nodes'] if node['focused']]
        mouse_stable = partial['key'] in focused and before_geom == after_geom
        case.record['configMouseClick'] = {'key': partial['key'], 'focused': focused,
                                           'geometryPreserved': before_geom == after_geom}
        case.equal('鼠标点击半露子控件聚焦且不改变滚动位置',
                   (partial['key'] in focused, before_geom == after_geom), (True, True))
        case.equal('鼠标点击后页脚保持固定', footer_y(after_layout), footer_before)
    else:
        case.record['configMouseClick'] = {'skipped': '无可用的半露内置规则子控件'}
    case.check(COMPOUND_FORM_REVEAL, {
        'lastVisible': _fully_visible(last_node),
        'middleVisible': _fully_visible(middle_node),
        'footerFixed': footer_y(final_layout) == footer_before and footer_y(middle_layout) == footer_before,
        'mouseStable': mouse_stable,
    }, {'lastVisible': True, 'middleVisible': True, 'footerFixed': True, 'mouseStable': True},
        observation={'lastKey': last_key, 'middleKey': middle_key})

    case.check(DYNAMIC_TAB_ORDER, {
        'recommendPending': [_rotation_matches(pending_forward, pending_visual),
                             _rotation_matches(pending_backward, list(reversed(pending_visual)))],
        'recommendReady': [_rotation_matches(ready_fwd, ready_visual),
                           _rotation_matches(ready_back, list(reversed(ready_visual)))],
        'sceneInitial': [_rotation_matches(initial_scene[3], initial_scene[2]),
                         _rotation_matches(initial_scene[4], list(reversed(initial_scene[2])))],
        'sceneChanged': [_rotation_matches(changed_scene[3], changed_scene[2]),
                         _rotation_matches(changed_scene[4], list(reversed(changed_scene[2])))],
    }, {'recommendPending': [True, True], 'recommendReady': [True, True],
        'sceneInitial': [True, True], 'sceneChanged': [True, True]},
        observation={'ready': ready_visual, 'changedScene': changed_scene[2]})