"""物品 Tooltip 专项巡检模板：单会话热切双语、真实服务端猫族同步与容器槽位真实悬停校验。"""
from dataclasses import replace
import argparse
import json
from pathlib import Path

from toolslib.repo import repo_root
from .autojs import ProbeError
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
CAT_STATES = [
    ('acquainted', 0, 0),
    ('trusted', 45, 0),
    ('best_friend', 100, 9),
]
NEEDS = LaunchNeeds(
    WITH_CLIENT,
    fixtures=fixture_files(ARENA, extra=('data/usb_probe/function/arena/tooltip.mcfunction',)),
    own_world=True, own_world_reason='在独立容器中巡检双语物品提示',
    modules=(
        ScriptModule('both', 'scripts/tooltip_inspect.js'),
        ScriptModule('client', 'scripts/loot_ui_inspect.js'),
    ),
)


def check_sample_issues(sample_id: str, shift: bool, cat_tag: str | None, data: dict, max_line_px: int) -> list[str]:
    """检查单条真实悬停 Tooltip 的目标可读性、未翻译键与超宽风险。"""
    label = sample_id + (f'_{cat_tag}' if cat_tag else '') + ('_shift' if shift else '')
    if not data.get('hovered'):
        return [f'[{label}] 容器槽位悬停未命中: {data.get("reason")}']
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


def _sync_cat_state(case: Case, favor: int, lives: int, established: bool) -> dict:
    """经服务端 CatFavorManager 写入真实状态，并等待真实 S2C 网络包同步到客户端。"""
    expected = case.action('server', f'Probe.setServerCatState({favor}, {lives}, {"true" if established else "false"})')
    wait_for(
        lambda: case.client.evaluate('Probe.catMirror()'),
        lambda mirror: mirror == expected,
        timeout=20,
    )
    return expected


def run_shared_session(
    root: Path,
    config: dict,
    artifact: Path,
    base_dir: Path,
    langs: list[str],
    items_filter: set[str] | None,
    shift_modes: list[bool],
    take_screenshots: bool,
    max_line_px: int,
    record: dict,
) -> None:
    """在单次双端会话内完成全部语种的 Tooltip 巡检，避免按语种重复启停 JVM。"""
    runtime = Runtime(root, base_dir, config, replace(NEEDS, language=langs[0]))
    case = Case(runtime, record)
    coverage_gaps = record['coverageGaps']
    try:
        runtime.prepare(artifact)
        runtime.start('server')

        case.client

        stage_arena(case)
        build_scene(case, 'function usb_probe:arena/tooltip')
        require_blocks(case, ((0, 100, 1), 'minecraft:chest'), ((1, 100, 1), 'minecraft:chest'))
        move_player(case, (0.5, 100, -0.5), (0, 35))
        case.action('server', 'Probe.command("gamemode survival UsbProbe")')
        chest_info = case.action('server', 'Probe.openTooltipChest()')
        case.defer('server', '(Probe.player().closeContainer(), true)')
        case.defer('server', 'Probe.setServerCatState(0, 0, false)')
        slots = chest_info['slots']
        wait_for(lambda: case.client.evaluate(f'Probe.containerReady({len(slots)})'), bool)

        for lang in langs:
            _switch_language_in_session(case, lang)
            results = []
            warnings = []
            record['locales'].append(dict(lang=lang, samples=results, warnings=warnings))
            for idx, sample_id in enumerate(slots):
                if items_filter and sample_id not in items_filter and not any(sample_id.startswith(f) for f in items_filter):
                    continue

                cat_variants = CAT_STATES if sample_id == 'hand_of_cat_self' else [(None, 0, 0)]
                for cat_tag, favor, lives in cat_variants:
                    if cat_tag is not None:
                        _sync_cat_state(case, favor, lives, True)
                    else:
                        _sync_cat_state(case, 0, 0, False)

                    case.client.evaluate(f'Probe.hoverContainerSlot({idx})')
                    wait_for(lambda: case.client.evaluate(f'Probe.isContainerSlotHovered({idx})'), bool, timeout=10)

                    for shift in shift_modes:
                        if shift:
                            # 不覆写全局 ClientTooltipBridge.Hooks；仅观测真实窗口是否具备 Shift 按下状态。
                            observed_shift = bool(case.client.evaluate('Probe.type("net.minecraft.client.gui.screens.Screen").hasShiftDown()'))
                            if not observed_shift:
                                coverage_gaps.append(dict(
                                    phase=lang,
                                    id=f'{sample_id}_shift',
                                    reason='隔离后台桌面未持有真实物理 Shift 按键态，按真实链路规则标为未覆盖而不伪造全局钩子',
                                ))
                                continue
                        tooltip_data = case.client.evaluate(f'Probe.inspectHoveredSlotTooltip({idx}, false)')
                        issues = check_sample_issues(sample_id, shift, cat_tag, tooltip_data, max_line_px)
                        warnings.extend(issues)

                        screenshot_rel = None
                        if take_screenshots:
                            suffix = (f'_{cat_tag}' if cat_tag else '') + ('_shift' if shift else '')
                            png_path = base_dir / 'screenshots' / lang / f'{sample_id}{suffix}.png'
                            capture = capture_frame(case, png_path)
                            screenshot_rel = f'screenshots/{lang}/{png_path.name}'
                            record['screenshots'].append(dict(capture, relative=screenshot_rel, language=lang,
                                                              source='ui-kit', purpose='acceptance'))

                        results.append(dict(
                            id=sample_id,
                            lang=lang,
                            catState=cat_tag,
                            shift=shift,
                            hasTooltipImage=tooltip_data.get('hasTooltipImage', False),
                            lines=tooltip_data['lines'],
                            issues=issues,
                            screenshot=screenshot_rel,
                        ))
            if items_filter and not results:
                raise ProbeError(f'语种 {lang} 未匹配任何 --items 样本: {sorted(items_filter)}')
            record['checks'].append(dict(id=f'tooltip-{lang}', basis='真实槽位悬停文案、行宽与富组件检查',
                                         source='container-tooltip', passed=not warnings, expected=[], actual=warnings))
    finally:
        case.close_session()


def render_markdown(report: dict) -> str:
    """生成便于人工审阅的 Markdown Tooltip 巡检报告。"""
    lines = [
        '# 物品 Tooltip 巡检报告',
        '',
        f'- 产物：`{report["artifact"]}`',
        f'- 最大行宽阈值：`{report["maxLinePx"]} px`',
        f'- 总样本数：`{sum(len(loc["samples"]) for loc in report["locales"])}`',
        f'- 告警数：`{len(report["warnings"])}`',
        '',
    ]
    if report['warnings']:
        lines.append('## 告警清单')
        lines.append('')
        for warning in report['warnings']:
            lines.append(f'- {warning}')
        lines.append('')

    for loc in report['locales']:
        lines.append(f'## 语言：{loc["lang"]}')
        lines.append('')
        for sample in loc['samples']:
            tag = sample['id']
            if sample['catState']:
                tag += f' ({sample["catState"]})'
            if sample['shift']:
                tag += ' [Shift]'
            lines.append(f'### `{tag}`')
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
    parser.add_argument('--items', help='逗号分隔的样本 ID 或前缀过滤')
    parser.add_argument('--screenshots', dest='screenshots', action='store_true', default=True, help='采集容器悬停 PNG')
    parser.add_argument('--no-screenshots', dest='screenshots', action='store_false', help='只检查文本/色值/宽度，不截 PNG')
    parser.add_argument('--max-line-px', type=int, default=DEFAULT_MAX_LINE_PX, help='单行最大像素宽度告警阈值')
    args = parser.parse_args(argv)

    root = repo_root()
    base_dir = resolve_run_directory(root, args.run_dir, prefix='tooltip-')
    config, _ = load_environment(args.config or root / DEFAULT_CONFIG_PATH, WITH_CLIENT)
    apply_cli_overrides(config, args)
    artifact_path = (args.artifact or root / 'build/probes/artifact.json').resolve()
    read_artifact(artifact_path)

    base_dir.mkdir(parents=True)

    langs = ['zh_cn', 'en_us'] if args.lang == 'both' else [args.lang]
    shift_modes = [False, True] if args.shift == 'both' else [args.shift == 'down']
    items_filter = {s.strip() for s in args.items.split(',') if s.strip()} if args.items else None

    report = dict(name='neoforge-inspect-tooltips', artifactDir=str(base_dir), artifact=str(artifact_path),
                  maxLinePx=args.max_line_px, framePolicy='required' if args.screenshots else 'text-only',
                  locales=[], checks=[], assertions=[], actions=[], screenshots=[], coverageGaps=[], cleanupErrors=[])
    failure = None
    try:
        run_shared_session(root, config, artifact_path, base_dir, langs, items_filter, shift_modes,
                           args.screenshots, args.max_line_px, report)
    except Exception as error:
        failure = error

    all_warnings = [warning for loc in report['locales'] for warning in loc['warnings']]
    coverage_gaps = report['coverageGaps']
    report['warnings'] = all_warnings
    if all_warnings:
        report.update(status=FAILED, failure='; '.join(all_warnings[:5]))
    elif failure is None and not coverage_gaps:
        report['status'] = PASSED
    summary = dict(maxLinePx=args.max_line_px, warningCount=len(all_warnings), gapCount=len(coverage_gaps))
    execution = ExecutionResult(report, 'gui', 'tooltip-report.json', summary, markdown=render_markdown)
    code = execution.finish(failure)
    print(f'Tooltip 巡检完成：{base_dir}（告警 {len(all_warnings)} 条，缺口 {len(coverage_gaps)} 条，退出码 {code}）')
    return code
