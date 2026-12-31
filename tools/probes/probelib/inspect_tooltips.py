"""物品 Tooltip 巡检：单会话切换语种，核对容器槽位和实际悬停状态。"""
from dataclasses import dataclass, replace
import argparse
import json
from pathlib import Path
import time

from toolslib.repo import repo_root
from .cases import Case
from .verdicts import wait_for
from .environment import DEFAULT_CONFIG_PATH, add_session_arguments, apply_cli_overrides, load_environment
from .execution import FAILED, PASSED, ExecutionResult
from .runtime import Runtime, read_artifact
from .definition import LaunchNeeds, ScriptModule, WITH_CLIENT
from .fixtures import ARENA, fixture_files
from .scenes import build_scene, move_player, require_blocks, stage_arena
from .screenshots import capture_frame
from .workspace import resolve_run_directory


DEFAULT_MAX_LINE_PX = 240
NEEDS = LaunchNeeds(
    WITH_CLIENT,
    fixtures=fixture_files(ARENA, extra=('data/usb_probe/function/arena/tooltip.mcfunction',)),
    own_world=True, own_world_reason='在独立容器中巡检双语物品提示',
    modules=(
        ScriptModule('both', 'scripts/tooltip_inspect.js'),
        ScriptModule('client', 'scripts/loot_ui_inspect.js'),
    ),
)


@dataclass(frozen=True, slots=True)
class TooltipTarget:
    id: str
    slot: int
    item: str
    components: str


def _sample_id(lang, item_id, shift):
    mode = 'down' if shift else 'up'
    return f'{lang}/{item_id}/{mode}'


def check_sample_issues(label: str, data: dict, max_line_px: int) -> list[str]:
    """检查真实悬停 Tooltip 的文本、未翻译键与超宽风险。"""
    if not data.get('lines'):
        return [f'[{label}] 悬停槽位未生成任何 Tooltip 文本行']
    issues = []
    for line in data['lines']:
        text = line['text']
        if ('unsuspiciousblock.' in text or 'key.unsuspiciousblock.' in text) and not text.startswith('['):
            issues.append(f'疑似未翻译键: {text}')
        if line['widthPx'] > max_line_px:
            issues.append(f'行宽超限 ({line["widthPx"]}px > {max_line_px}px): {text}')
    return [f'[{label}] {msg}' for msg in issues]


def _switch_language_in_session(case: Case, lang: str) -> None:
    current = case.client.evaluate('String(Probe.client().getLanguageManager().getSelected())')
    if current == lang:
        return
    case.action('client', f'Probe.lootUiSwitchLanguage({json.dumps(lang)})')
    wait_for(
        lambda: case.client.evaluate('Probe.lootUiLanguageState()'),
        lambda state: state['done'] and not state['overlay'] and state['selected'] == lang,
        timeout=60,
    )


def _inspect_sample(case, target, lang, shift, locale, max_line_px, take_screenshots):
    sample_id = _sample_id(lang, target.id, shift)
    expected = dict(hovered=True, lang=lang, slot=target.slot, item=target.item,
                    shiftObserved=shift, components=target.components)
    with case.step(label=sample_id, purpose='observation') as step:
        step['checks'].append(sample_id)
        tooltip = case.client.evaluate('Probe.inspectHoveredSlotTooltip()')
        actual = tooltip['input']
        if actual != expected or actual['shiftObserved'] is not shift:
            case.record['coverageGaps'].append(dict(
                phase=lang, id=sample_id, reason='悬停输入与指定样本不符',
                expected=expected, actual=actual, stepId=step['id'],
            ))
            return

        screenshot = None
        if take_screenshots:
            stem = target.id + ('_shift' if shift else '')
            screenshot = f'screenshots/{lang}/{stem}.png'
            step['requiredFrames'].append(screenshot)
            capture = capture_frame(case, case.runtime.directory / screenshot)
            after = case.client.evaluate('Probe.hoveredTooltipInput()')
            matched = after == actual and after['shiftObserved'] is shift
            capture.update(relative=screenshot, language=actual['lang'], sampleId=sample_id, scene='natural',
                           actionId=case.last_action, stepId=step['id'],
                           purpose='acceptance' if matched else 'diagnostic')
            step['frames'].append(screenshot)
            case.record['screenshots'].append(capture)
            if not matched:
                case.record['coverageGaps'].append(dict(
                    phase=lang, id=sample_id, reason='截图期间悬停输入改变',
                    expected=expected, before=actual, actual=after, stepId=step['id'],
                ))
                return
            step['afterCapture'] = after

        issues = check_sample_issues(sample_id, tooltip, max_line_px)
        locale['samples'].append(dict(
            sampleId=sample_id, hasTooltipImage=tooltip['hasTooltipImage'], lines=tooltip['lines'], screenshot=screenshot,
        ))
        case.record['checks'].append(dict(
            id=sample_id, stepId=step['id'], source='container-tooltip',
            basis='语种、槽位、物品组件与 Shift 匹配，提示文案与行宽合规',
            passed=not issues, expected=[], actual=issues, observation=actual, actionIds=step['actions'],
            evidence=[screenshot] if screenshot else [],
        ))


def run_shared_session(
    case: Case,
    artifact: Path,
    langs: list[str],
    items_filter: set[str],
    shift_modes: list[bool],
    take_screenshots: bool,
    max_line_px: int,
) -> None:
    """在单次双端会话内完成全部语种的 Tooltip 巡检，避免按语种重复启停 JVM。"""
    record = case.record
    case.runtime.prepare(artifact)
    case.runtime.start('server')
    client = case.client
    stage_arena(case)
    build_scene(case, 'function usb_probe:arena/tooltip')
    require_blocks(case, ((0, 100, 1), 'minecraft:chest'), ((1, 100, 1), 'minecraft:chest'))
    move_player(case, (0.5, 100, -0.5), (0, 35))
    case.action('server', 'Probe.command("gamemode survival UsbProbe")')
    case.defer('server', '(Probe.player().closeContainer(), true)')
    slots = case.action('server', 'Probe.openTooltipChest()')
    targets = [TooltipTarget(**slot) for slot in slots]
    ids = {target.id for target in targets}
    chosen = [target for target in targets if not items_filter or target.id in items_filter]
    requested = [target.id for target in chosen]
    missing = sorted(items_filter - ids)
    record['selection'] = dict(languages=langs, shiftModes=shift_modes, requested=sorted(items_filter),
                               selected=requested, unselected=sorted(ids.difference(requested)))
    for lang in langs:
        for item_id in [*requested, *missing]:
            for shift in shift_modes:
                sample_id = _sample_id(lang, item_id, shift)
                record['requiredChecks'].append(sample_id)
                if item_id in missing:
                    record['coverageGaps'].append(dict(phase=lang, id=sample_id, reason=f'样本箱无此选择项：{item_id}'))
    if not chosen:
        return

    wait_for(lambda: client.evaluate(f'Probe.containerReady({len(slots)})'), bool)
    for lang in langs:
        _switch_language_in_session(case, lang)
        locale = dict(lang=lang, samples=[])
        record['locales'].append(locale)
        for target in chosen:
            with case.step(label=f'准备 {lang}/{target.id}', purpose='setup'):
                case.action('client', f'Probe.hoverContainerSlot({target.slot})')
                # 指针位置要到下一帧才反映在活动槽位上；到时仍未命中则逐项保留实际输入。
                deadline = time.monotonic() + 10
                wait_for(lambda: client.evaluate('Probe.hoveredTooltipInput()'),
                         lambda view: view.get('slot') == target.slot or time.monotonic() >= deadline)
            for shift in shift_modes:
                _inspect_sample(case, target, lang, shift, locale, max_line_px, take_screenshots)


def render_markdown(report: dict) -> str:
    """生成便于人工审阅的 Markdown Tooltip 巡检报告。"""
    inputs = {check['id']: check['observation'] for check in report['checks']}
    warnings = [issue for check in report['checks'] for issue in check['actual']]
    lines = [
        '# 物品 Tooltip 巡检报告',
        '',
        f'- 产物：`{report["artifact"]}`',
        f'- 最大行宽阈值：`{report["maxLinePx"]} px`',
        f'- 总样本数：`{len(inputs)}`',
        f'- 告警数：`{len(warnings)}`',
        '',
    ]
    if report['coverageGaps']:
        lines.extend(['## 未覆盖样本', ''])
        for gap in report['coverageGaps']:
            lines.append(f'- `{gap["id"]}`：{gap["reason"]}')
        lines.append('')
    if warnings:
        lines.extend(['## 告警清单', ''])
        lines.extend(f'- {warning}' for warning in warnings)
        lines.append('')

    for loc in report['locales']:
        lines.append(f'## 语言：{loc["lang"]}')
        lines.append('')
        for sample in loc['samples']:
            actual = inputs[sample['sampleId']]
            lines.append(f'### `{sample["sampleId"]}`')
            lines.append(f'- {actual["lang"]} 槽位 {actual["slot"]}：`{actual["item"]}`，Shift 实测：`{actual["shiftObserved"]}`')
            if actual['components'] != '{}':
                lines.append(f'- 组件：`{actual["components"]}`')
            if sample['hasTooltipImage']:
                lines.append('- 富组件：`TooltipComponent` 图像预览存在')
            if sample['screenshot']:
                lines.append(f'- 截图：`{sample["screenshot"]}`')
            lines.append('')
            lines.append('| # | 宽度(px) | 文本 | 颜色片段 |')
            lines.append('|---:|---:|---|---|')
            for line in sample['lines']:
                spans = ', '.join(
                    f'`{s["hex"] or "default"}{"*" if s["italic"] else ""}`:{s["text"]}'
                    for s in line['spans']
                )
                lines.append(f'| {line["index"]} | {line["widthPx"]} | {line["text"]} | {spans} |')
            lines.append('')
    return '\n'.join(lines)


def main(argv) -> int:
    parser = argparse.ArgumentParser(prog='run.py inspect-tooltips', description=__doc__)
    add_session_arguments(parser, include_heap=True)
    parser.add_argument('--lang', choices=('zh_cn', 'en_us', 'both'), default='both', help='检查语种')
    parser.add_argument('--shift', choices=('up', 'down', 'both'), default='up', help='Shift 展开模式（仅在真实按键可达时观测）')
    parser.add_argument('--items', help='逗号分隔的精确样本 ID')
    parser.add_argument('--screenshots', dest='screenshots', action='store_true', default=True, help='采集容器悬停 PNG')
    parser.add_argument('--no-screenshots', dest='screenshots', action='store_false', help='只检查文本/色值/宽度，不截 PNG')
    parser.add_argument('--max-line-px', type=int, default=DEFAULT_MAX_LINE_PX, help='单行最大像素宽度告警阈值')
    args = parser.parse_args(argv)
    items_filter = {item.strip() for item in args.items.split(',')} if args.items is not None else set()
    if '' in items_filter:
        parser.error('--items 需要非空的精确样本 ID')

    root = repo_root()
    base_dir = resolve_run_directory(root, args.run_dir, prefix='tooltip-')
    config, _ = load_environment(args.config or root / DEFAULT_CONFIG_PATH, WITH_CLIENT)
    apply_cli_overrides(config, args)
    artifact_path = (args.artifact or root / 'build/probes/artifact.json').resolve()
    read_artifact(artifact_path)

    base_dir.mkdir(parents=True)

    langs = ['zh_cn', 'en_us'] if args.lang == 'both' else [args.lang]
    shift_modes = [False, True] if args.shift == 'both' else [args.shift == 'down']

    report = dict(name='neoforge-inspect-tooltips', artifactDir=str(base_dir), artifact=str(artifact_path),
                  maxLinePx=args.max_line_px, framePolicy='required' if args.screenshots else 'text-only',
                  locales=[], requiredChecks=[], checks=[], assertions=[], actions=[], screenshots=[],
                  coverageGaps=[], cleanupErrors=[])
    runtime = Runtime(root, base_dir, config, replace(NEEDS, language=langs[0]))
    case = Case(runtime, report)
    failure = None
    try:
        run_shared_session(case, artifact_path, langs, items_filter, shift_modes, args.screenshots, args.max_line_px)
    except BaseException as error:
        failure = error

    warnings = [issue for check in report['checks'] for issue in check['actual']]
    coverage_gaps = report['coverageGaps']
    if warnings:
        report.update(status=FAILED, failure='; '.join(warnings[:5]))
    elif failure is None and not coverage_gaps:
        report['status'] = PASSED
    summary = dict(maxLinePx=args.max_line_px, warningCount=len(warnings), gapCount=len(coverage_gaps))
    execution = ExecutionResult(report, 'gui', 'tooltip-report.json', summary, markdown=render_markdown)
    code = execution.finish_session(failure, case=case)
    print(f'Tooltip 巡检完成：{base_dir}（告警 {len(warnings)} 条，缺口 {len(coverage_gaps)} 条，退出码 {code}）')
    return code
