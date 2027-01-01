"""UI 回归场景只描述目标、操作和结果；输入、几何及证据复用既有 Case。"""
from dataclasses import replace
import json

from .autojs import ProbeError
from .definition import LaunchNeeds, ScriptModule, WITH_CLIENT, probe
from .fixtures import UI_EVOLUTION, fixture_files
from .journal_scenes import (
    JOURNAL_UI, SCAN_TABLE, active_log_detail, ensure_discovered_table,
    ensure_scanned_table, open_journal, open_log_list, select_probe_table,
)
from .scenes import ARENA_POSITION, move_player, stage_arena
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
    taken = ensure_scanned_table(case)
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
    'ui-log-retention', purpose='日志保留设置、输入校验与一次性裁剪', order=14,
    surface='gui',
    required=(RETENTION_LIMIT,),
    needs=JOURNAL_UI,
    suites=('journal-ui',),
)
def ui_log_retention(case):
    table = SCAN_TABLE
    ensure_scanned_table(case)
    case.defer('server', f'Probe.command("execute as UsbProbe run usb journal reset {table}")')
    select_probe_table(case, table)
    retention = 'screen.unsuspiciousblock.archaeology_journal.log_retention.'
    case.action('client', 'Probe.guiScale(2)')
    case.resize(1100, 720)
    open_log_list(case)
    with case.step(RETENTION_LIMIT, frames=('retention-narrow',)):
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


def _open_form_journal(case):
    case.client
    stage_arena(case)
    move_player(case, ARENA_POSITION)
    case.action('server', 'Probe.command("item replace entity UsbProbe hotbar.1 with unsuspiciousblock:archaeology_journal")')
    open_journal(case)
    case.action('client', 'Probe.guiScale(2)')
    case.resize(1100, 720)


MANAGEMENT_DRAFT = Check('management-draft', '切换语言与缩放窗口后保留未保存名称', '管理详情活动文本字段')


@probe(
    'ui-management-draft', purpose='管理名称草稿、语言弹窗与放弃未保存修改', order=14,
    surface='gui', required=(MANAGEMENT_DRAFT,), needs=JOURNAL_UI, suites=('journal-ui',),
)
def ui_management_draft(case):
    with case.step(label='准备管理权限和笔记', purpose='setup'):
        case.client
        case.own_scene()
        case.action('server', 'Probe.command("op UsbProbe")')
        _open_form_journal(case)
    table = SCAN_TABLE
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
    with case.step(MANAGEMENT_DRAFT, frames=('management-narrow', 'language-modal')):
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
        case.check(MANAGEMENT_DRAFT, field['value'], 'Probe draft EN')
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


def _lightbox_nodes(layout):
    nodes = layout['nodes']
    modal = next(i for i, node in enumerate(nodes) if node['kind'] == 'MODAL' and node['visible'])
    viewport = next(i for i, node in enumerate(nodes)
                    if node['parent'] == modal and node['kind'] == 'FRAME')
    content = []
    for node in nodes[viewport + 1:]:
        if node['depth'] <= nodes[viewport]['depth']:
            break
        content.append(node)
    actions = [node for node in content
               if node['key'].startswith('lightbox/') and node['hasTarget'] and node['visible']
               and node['clip']['width'] > 0 and node['clip']['height'] > 0]
    return viewport, content, actions


def _tab_access(forward, backward, field, targets):
    wanted = set(targets)

    def visited(sequence):
        return {node[field] for focused in sequence for node in focused}

    return [wanted <= visited(forward), wanted <= visited(backward)]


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


LIGHTBOX_TARGET_GATE = Check('lightbox-target-gate', '灯箱内重叠热点、滚动条、空白区与上层浮层遮挡的目标判定', 'Screen.isLayoutTarget 与只读命中')
READONLY_NO_SIDE_EFFECTS = Check('readonly-no-side-effects', '只读命中与网格批量读取不改动界面状态', '读取前后布局与控件状态')
DYNAMIC_TAB_ACCESS = Check('dynamic-tab-access', 'Tab 与 Shift+Tab 可访问推荐浮层和场景栏的动态按钮', '键盘焦点序列')
COMPOUND_FORM_REVEAL = Check('compound-form-reveal', '复合表单键盘滚入子控件并保持页脚固定', 'UiFormBody 控件布局')
SCENE_SUMMARY_TOOLTIP = Check('scene-summary-tooltip', '场景摘要可访问名称完整且命中时有提示', '场景栏控件与富提示')


@probe(
    'ui-evolution', purpose='0.2.0 灯箱命中、只读查询、动态导航、复合滚入与摘要提示', order=15,
    surface='gui',
    required=(
        LIGHTBOX_TARGET_GATE,
        READONLY_NO_SIDE_EFFECTS,
        DYNAMIC_TAB_ACCESS,
        COMPOUND_FORM_REVEAL,
        SCENE_SUMMARY_TOOLTIP,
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

    def collect_scene_access(layout):
        keys = [node['key'] for node in layout['nodes']
                if node['key'].startswith('journal/scenario/') and node['visible']
                and node['enabled'] and node['clip']['width'] > 0 and node['clip']['height'] > 0]
        with case.step(DYNAMIC_TAB_ACCESS):
            forward = case.action('client', 'Probe.uiTabSequence(90, 0)')
            backward = case.action('client', 'Probe.uiTabSequence(90, 1)')
        return keys, _tab_access(forward, backward, 'key', keys)

    layout = wait_for(lambda: case.client.evaluate('Probe.layout()'), ready_grid, timeout=60)
    item = next(node for node in layout['nodes']
                if node['key'].startswith('item:') and node['visible'] and node['clip']['width'] > 0)
    item_point = _center(item)

    with case.step(READONLY_NO_SIDE_EFFECTS):
        burst = case.action('client',
                            f'Probe.uiReadOnlyBurst({item_point[0]}, {item_point[1]}, "journal/scenario/scene", 0)')
    case.equal('已就绪网格存在活动单元格', bool(burst['cells']), True)
    case.equal('批量读取覆盖活动网格槽位', bool(burst['batch']), True)

    # 防抖搜索：键入后阻塞超过防抖窗口再只读，不应因只读查询而提前提交。
    case.click({'key': 'journal/search'})
    with case.step(READONLY_NO_SIDE_EFFECTS):
        debounce = case.action(
            'client',
            f'(function() {{ Probe.replaceText("zzzz-no-match"); '
            f'var result = Probe.uiReadOnlyBurst({item_point[0]}, {item_point[1]}, "journal/scenario/scene", 260); '
            f'Probe.replaceText("@usb_probe"); return result; }})()')

    layout = wait_for(lambda: case.client.evaluate('Probe.layout()'),
                      lambda value: any(node['key'] == 'journal/scenario/scene' and node['visible'] and node['enabled']
                                        and node['clip']['width'] > 0 for node in value['nodes']), timeout=30)
    initial_keys, initial_access = collect_scene_access(layout)
    case.equal('初始场景栏存在可聚焦控件', bool(initial_keys), True)

    # 场景灯箱与推荐浮层。
    case.click('journal/tab/scenario')
    heading = _label(case, SCENARIO_PREFIX + 'conditions.heading')
    wait_for(lambda: case.client.evaluate('Probe.layout()'),
             lambda value: any(node['text'] == heading for node in value['nodes']), timeout=30)
    case.resize(1000, 600)
    expand_label = _label(case, SCENARIO_PREFIX + 'frame.expand')
    with case.step(LIGHTBOX_TARGET_GATE):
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
    _, content_nodes, action_nodes = _lightbox_nodes(lightbox)

    # 推荐浮层：点击灯箱内阻塞分支的求解按钮，并在同一客户端求值内记录等待态。
    card_actions = [node for node in content_nodes
                    if node['key'].startswith('lightbox/card_action_') and node['visible']
                    and node['clip']['width'] > 0 and node['clip']['height'] > 0]
    if not card_actions:
        action_keys = [node['key'] for node in action_nodes]
        raise AssertionError(f'场景灯箱内缺少阻塞分支求解热点: {action_keys}')
    recommend_x, recommend_y = _center(card_actions[0])
    with case.step(DYNAMIC_TAB_ACCESS):
        pending_view = case.action(
            'client',
            f'(function() {{ Probe.uiClickAt({recommend_x}, {recommend_y}); '
            'var pending = Probe.layout(); '
            'var forward = Probe.uiTabSequence(12, 0); var backward = Probe.uiTabSequence(12, 1); '
            'return {pending: pending, forward: forward, backward: backward}; })()')
    retry_label = _label(case, SCENARIO_PREFIX + 'recommend.retry')
    cancel_label = _label(case, 'gui.cancel')
    apply_label = _label(case, SCENARIO_PREFIX + 'recommend.apply_calculate')
    save_label = _label(case, SCENARIO_PREFIX + 'params.apply_only')
    pending_controls = _visible_controls(pending_view['pending'], [retry_label, cancel_label], enabled_only=False)
    case.equal('推荐浮层等待态暴露重试与取消且重试禁用',
               {name: node['enabled'] for name, node in pending_controls.items()},
               {retry_label: False, cancel_label: True})
    pending_access = _tab_access(pending_view['forward'], pending_view['backward'], 'name', [cancel_label])

    ready_controls = [apply_label, save_label, cancel_label]
    wait_for(lambda: case.client.evaluate('Probe.layout()'),
             lambda value: len(_visible_controls(value, ready_controls)) == len(ready_controls), timeout=60)
    with case.step(DYNAMIC_TAB_ACCESS):
        ready_forward = case.action('client', 'Probe.uiTabSequence(12, 0)')
        ready_backward = case.action('client', 'Probe.uiTabSequence(12, 1)')
    ready_access = _tab_access(ready_forward, ready_backward, 'name', ready_controls)
    case.click({'kind': 'CONTROL', 'name': cancel_label})

    # 灯箱重叠热点、滚动条、空白区与展示热点。
    overlap_layout = wait_for(lambda: case.client.evaluate('Probe.layout()'),
                              lambda value: any(node['key'] == 'lightbox/sb_params' for node in value['nodes']),
                              timeout=30)
    params_node = next(node for node in overlap_layout['nodes']
                       if node['key'] == 'lightbox/sb_params' and node['clip']['width'] > 0)
    params_x, params_y = _center(params_node)
    params_hit = case.action('client', f'Probe.uiHitInfo({params_x}, {params_y})')
    case.equal('可操作热点真实命中归入叶子目标',
               case.client.evaluate(f'Probe.uiTargetAt("lightbox/sb_params", {params_x}, {params_y})'), True)
    case.equal('可操作热点归属链含叶子目标',
               (params_hit.get('hasFocus'), any('BoardTarget' in kind for kind in params_hit.get('kinds', []))),
               (True, True))

    viewport_index, content_nodes, action_nodes = _lightbox_nodes(overlap_layout)
    viewport = overlap_layout['nodes'][viewport_index]
    action_keys = [node['key'] for node in action_nodes]
    overflow = max((node['y'] + node['height'] for node in content_nodes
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
    display_node = next((node for node in content_nodes
                         if node['kind'] == 'ROW' and not node['key'] and not node['hasTarget']
                         and node['visible'] and node['clip']['width'] > 0 and node['clip']['height'] > 0), None)
    display_x, display_y = _center(display_node) if display_node else (None, None)
    display_hit = case.action('client', f'Probe.uiHitInfo({display_x}, {display_y})') if display_node else None
    display_targets = case.action(
        'client', f'Probe.uiAnyTargetAt({json.dumps(action_keys)}, {display_x}, {display_y})') if display_node else None

    overlap_record = None
    topmost_result = None
    for first, lower in enumerate(action_nodes):
        for upper in action_nodes[first + 1:]:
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
        start_x = params_node['x']
        for _ in range(6):
            case.action('client', 'Probe.key(263,0)')
            panned = case.stable_layout()
            p_view_index, _, p_actions = _lightbox_nodes(panned)
            p_view = panned['nodes'][p_view_index]
            strip = {'x': p_view['clip']['x'] + p_view['clip']['width'] - 6,
                     'y': p_view['clip']['y'] + 2, 'width': 4, 'height': p_view['clip']['height'] - 4}
            for node in p_actions:
                shared = _rect_intersection(node['clip'], strip)
                if not shared:
                    continue
                ox = shared['x'] + shared['width'] / 2.0
                oy = shared['y'] + shared['height'] / 2.0
                hit = case.action('client', f'Probe.uiHitInfo({ox}, {oy})')
                target = case.client.evaluate(f'Probe.uiTargetAt({json.dumps(node["key"])}, {ox}, {oy})')
                moved_to = next((n['x'] for n in panned['nodes'] if n['key'] == 'lightbox/sb_params'), None)
                overlap_record = {'kind': 'scrollbar-over-action', 'upper': 'scrollbar', 'lower': node['key'],
                                  'point': [ox, oy], 'hitFocus': hit.get('hasFocus'), 'lowerTarget': target,
                                  'focus': focus, 'panStartX': start_x, 'panEndX': moved_to}
                topmost_result = [not hit.get('hasFocus'), not target]
                break
            if overlap_record is not None:
                viewport = p_view
                action_nodes = p_actions
                action_keys = [node['key'] for node in action_nodes]
                params_node = next(node for node in panned['nodes']
                                   if node['key'] == 'lightbox/sb_params' and node['clip']['width'] > 0)
                params_x, params_y = _center(params_node)
                break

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
        observation={'viewport': viewport, 'blank': blank, 'display': display_node, 'overlap': overlap_record})

    # 关闭灯箱回到场景页，修改选择以触发场景栏按钮变化。
    case.action('client', 'Probe.key(256,0)')
    wait_for(lambda: case.client.evaluate('Probe.layout()'),
             lambda value: not any(node['kind'] == 'MODAL' for node in value['nodes']), timeout=20)
    with case.step(SCENE_SUMMARY_TOOLTIP):
        scenario = f'Probe.uiScenarioSnapshot({json.dumps(table)})'
        before = case.client.evaluate(scenario)
        option = next(option for group in before['activeGroups'] for option in group['options']
                      if not option['selected'] and not option['disabled'])
        point = case.client.evaluate(f'Probe.uiRevealRow({json.dumps(option["label"])}, null)')
        case.action('client', f'Probe.uiClickAt({point["x"]}, {point["y"]})')
        wait_for(lambda: case.client.evaluate(scenario), lambda value: value['input'] != before['input'], timeout=20)
        case.click('journal/tab/archaeology')
    layout = wait_for(lambda: case.client.evaluate('Probe.layout()'), ready_grid, timeout=60)
    changed_keys, changed_access = collect_scene_access(layout)
    case.equal('场景栏条件按钮随状态变化', set(changed_keys) != set(initial_keys), True)

    scene = _node_by_key(layout, 'journal/scenario/scene')
    scene_x, scene_y = _center(scene)
    has_tooltip = case.client.evaluate(f'Probe.uiTooltipAt({scene_x}, {scene_y})')
    case.screenshot('scenario-summary-ellipsis')
    case.check(SCENE_SUMMARY_TOOLTIP, {
        'accessibleName': bool(scene['name'].strip()) and scene['name'] == scene['text'],
        'hasTooltip': has_tooltip,
    }, {'accessibleName': True, 'hasTooltip': True}, observation={'node': scene})

    # 只读未提交与卸载读取：未完成布局或移除后返回空且不触发准备。
    with case.step(READONLY_NO_SIDE_EFFECTS):
        uncommitted = case.action('client', 'Probe.uiUncommittedRead()')
        removed = case.action('client', 'Probe.uiRemovedRead()')
    case.check(READONLY_NO_SIDE_EFFECTS, {
        'burstStatePreserved': burst['unchanged'],
        'debouncePreserved': debounce['unchanged'],
        'uncommitted': uncommitted,
        'removed': removed,
    }, {'burstStatePreserved': True, 'debouncePreserved': True,
        'uncommitted': {'committed': False, 'nodes': 0, 'hit': None, 'cellsNull': True, 'batchNull': True},
        'removed': {'committed': False, 'nodes': 0, 'hit': None}})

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
    toggles = [node['key'] for node in layout['nodes'] if node['key'].startswith('loot-tracking/builtin/')]
    if not toggles:
        raise AssertionError('缺少复合内置规则控件')

    last_key = toggles[-1]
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
    case.screenshot('config-compound-reveal')

    middle_key = toggles[len(toggles) // 2]
    with case.step(COMPOUND_FORM_REVEAL):
        focus_middle = case.action('client', f'Probe.uiFocusUntil("key", {json.dumps(middle_key)}, 160)')
    case.equal('Tab 可到达内置规则中间子控件', focus_middle.get('found'), True)
    middle_layout = wait_for(lambda: case.client.evaluate('Probe.layout()'), target_visible(middle_key), timeout=30)
    middle_node = _node_by_key(middle_layout, middle_key)

    partial = next((node for node in middle_layout['nodes']
                    if node['key'].startswith('loot-tracking/builtin/') and node['visible']
                    and 0 < node['clip']['height'] < node['height']), None)
    if partial is None:
        case.action('client', 'Probe.client().screen.mouseScrolled(160, 90, 0, -1)')
        partial = next((node for node in case.stable_layout()['nodes']
                        if node['key'].startswith('loot-tracking/builtin/') and node['visible']
                        and 0 < node['clip']['height'] < node['height']), None)
    mouse_stable = False
    if partial is not None:
        px = partial['clip']['x'] + partial['clip']['width'] / 2
        py = partial['clip']['y'] + min(partial['clip']['height'] - 1, partial['clip']['height'] / 2)
        with case.step(COMPOUND_FORM_REVEAL):
            case.action('client', f'Probe.uiClickAt({px}, {py})')
        after_layout = case.stable_layout()
        clicked = _node_by_key(after_layout, partial['key'])
        mouse_stable = clicked['focused'] and clicked['y'] == partial['y'] and clicked['clip'] == partial['clip']
        case.equal('鼠标点击后页脚保持固定', footer_y(after_layout), footer_before)
    case.check(COMPOUND_FORM_REVEAL, {
        'lastVisible': _fully_visible(last_node),
        'middleVisible': _fully_visible(middle_node),
        'footerFixed': footer_y(final_layout) == footer_before and footer_y(middle_layout) == footer_before,
        'mouseStable': mouse_stable,
    }, {'lastVisible': True, 'middleVisible': True, 'footerFixed': True, 'mouseStable': True},
        observation={'lastKey': last_key, 'middleKey': middle_key})

    case.check(DYNAMIC_TAB_ACCESS, {
        'recommendPending': pending_access,
        'recommendReady': ready_access,
        'sceneInitial': initial_access,
        'sceneChanged': changed_access,
    }, {'recommendPending': [True, True], 'recommendReady': [True, True],
        'sceneInitial': [True, True], 'sceneChanged': [True, True]},
        observation={'ready': ready_controls, 'changedScene': changed_keys})
