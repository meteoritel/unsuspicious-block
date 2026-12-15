"""原始记录是唯一判定源，展示报告按已持久化状态派生为固定四块首页与规范 JUnit XML。"""
import html
import json
import math
from pathlib import Path
from typing import Any
from urllib.parse import quote
import xml.etree.ElementTree as ET

from .log_scanner import scan_run_logs


_SESSION_PATTERNS = (
    'manifest.json',
    'plan.json',
    'result.json',
    'index.html',
    'junit.xml',
    '*.log',
    '*.jsonl',
    'probe-contracts.json',
    'spark-summary.txt',
    'spark-metrics.json',
    'server-shutdown-jstack*.txt',
    '*.sparkprofile',
    'conditions-*.json',
    '*.png',
)

_ROOT_EXTRA_PATTERNS = (
    'result.json',
    'batch.json',
    'plan.json',
    'benchmark.json',
    'tooltip-report.json',
    'tooltip-report.md',
    'client-assertions.json',
    'observation-*-server.json',
    'conditions-*.json',
)


def _sanitize_for_json(value: Any) -> Any:
    if isinstance(value, float):
        if math.isnan(value):
            return 'NaN'
        if math.isinf(value):
            return 'Infinity' if value > 0 else '-Infinity'
        return value
    if isinstance(value, dict):
        return {str(key): _sanitize_for_json(item) for key, item in value.items()}
    if isinstance(value, (list, tuple)):
        return [_sanitize_for_json(item) for item in value]
    return value


def _dump_json(value: Any) -> str:
    return json.dumps(_sanitize_for_json(value), ensure_ascii=False, indent=2, allow_nan=False)


def _normalize_actions(raw_actions: Any) -> list[dict]:
    """报告边界适配器：保留原始形状，将字典动作与列表动作统一投影为带 id 的列表。"""
    if isinstance(raw_actions, dict):
        normalized = []
        for key, value in raw_actions.items():
            if isinstance(value, dict):
                normalized.append({'id': str(key), **value})
            else:
                normalized.append({'id': str(key), 'value': value})
        return normalized
    if isinstance(raw_actions, list):
        normalized = []
        for index, item in enumerate(raw_actions):
            if isinstance(item, dict):
                entry = dict(item)
                entry.setdefault('id', f'action-{index}')
                normalized.append(entry)
            else:
                normalized.append({'id': f'action-{index}', 'value': item})
        return normalized
    return []


def _collect_files(directory: Path, bases: list[Path]) -> list[str]:
    collected = []
    seen = set()

    def add(path: Path):
        if not path.is_file():
            return
        rel = path.relative_to(directory).as_posix()
        if rel not in seen:
            seen.add(rel)
            collected.append(rel)

    for pattern in (*_SESSION_PATTERNS, *_ROOT_EXTRA_PATTERNS):
        for path in sorted(directory.glob(pattern)):
            add(path)
    screenshots_dir = directory / 'screenshots'
    if screenshots_dir.is_dir():
        for path in sorted(screenshots_dir.rglob('*.png')):
            add(path)
    for side in ('server', 'client'):
        crash_dir = directory / side / 'crash-reports'
        if crash_dir.is_dir():
            for path in sorted(crash_dir.glob('crash-*.txt')):
                add(path)
    for base in bases:
        if not base.is_dir():
            continue
        for pattern in _SESSION_PATTERNS:
            for path in sorted(base.glob(pattern)):
                add(path)
        for side in ('server', 'client'):
            crash_dir = base / side / 'crash-reports'
            if crash_dir.is_dir():
                for path in sorted(crash_dir.glob('crash-*.txt')):
                    add(path)
        spark_dir = base / 'server/config/spark'
        if spark_dir.is_dir():
            for path in sorted(spark_dir.glob('*.sparkprofile')):
                add(path)
    return collected


def _evidence_links(directory: Path, session_prefix: Path, evidence_items: Any, fallback_links: list[str]) -> list[str]:
    links = []
    if isinstance(evidence_items, (list, tuple)):
        for rel in evidence_items:
            if not isinstance(rel, str) or not rel:
                continue
            target = (session_prefix / rel).as_posix() if session_prefix != Path('.') else rel
            if (directory / target).is_file():
                links.append(f'<a href="{quote(target)}">{html.escape(Path(rel).name)}</a>')
            elif (directory / rel).is_file():
                links.append(f'<a href="{quote(rel)}">{html.escape(Path(rel).name)}</a>')
    return links or fallback_links


def _render_check_item(
    check: dict,
    anchors: dict[str, str],
    fallback_links: list[str],
    directory: Path,
    session_prefix: Path,
) -> str:
    status = check.get('status')
    passed = check.get('passed')
    if status in ('blocked', 'not_covered'):
        badge = 'BLOCKED'
    elif status == 'skipped':
        badge = 'SKIPPED'
    elif passed is True or status == 'pass':
        badge = 'PASS'
    elif passed is False or status == 'fail':
        badge = 'FAIL'
    else:
        badge = 'INFO'
    related = [
        f'<a href="#{anchors[action]}">{html.escape(str(action))}</a>'
        for action in check.get('actionIds', [])
        if action in anchors
    ]
    if not related:
        related = _evidence_links(directory, session_prefix, check.get('evidence'), fallback_links)
    refs = f' · {", ".join(related)}' if related else ''
    detail = []
    if phase := check.get('phase'):
        detail.append(f'阶段: {html.escape(str(phase))}')
    if (generation := check.get('generation')) is not None:
        detail.append(f'代次: {html.escape(str(generation))}')
    if basis := check.get('basis'):
        detail.append(f'依据: {html.escape(str(basis))}')
    if source := check.get('source'):
        detail.append(f'来源: {html.escape(str(source))}')
    if reason := check.get('reason'):
        detail.append(f'原因: {html.escape(str(reason))}')
    meta = f' ({"; ".join(detail)})' if detail else ''
    diff_html = ''
    if badge in ('FAIL', 'BLOCKED') and ('expected' in check or 'actual' in check):
        diff_html = (
            f'<br><small>预期: <code>{html.escape(_dump_json(check.get("expected")))}</code> · '
            f'实测: <code>{html.escape(_dump_json(check.get("actual")))}</code></small>'
        )
    return f'<li><strong>[{badge}]</strong> {html.escape(str(check.get("id", "check")))}{meta}{refs}{diff_html}</li>'


def _render_assertion_item(
    item: dict,
    anchors: dict[str, str],
    fallback_links: list[str],
    directory: Path,
    session_prefix: Path,
) -> str:
    raw_status = item.get('status')
    if raw_status in ('blocked', 'not_covered'):
        badge = 'BLOCKED'
    elif raw_status == 'skipped':
        badge = 'SKIPPED'
    elif raw_status == 'fail' or (raw_status is None and item.get('passed') is False):
        badge = 'ASSERT FAIL'
    elif raw_status == 'pass' or item.get('passed') is True:
        badge = 'PASS'
    else:
        badge = 'INFO'

    name = item.get('id') or item.get('label') or 'assertion'
    detail = []
    if phase := item.get('phase'):
        detail.append(f'阶段: {html.escape(str(phase))}')
    if (generation := item.get('generation')) is not None:
        detail.append(f'代次: {html.escape(str(generation))}')
    if table := item.get('table'):
        detail.append(f'表: {html.escape(str(table))}')
    if reason := item.get('reason'):
        detail.append(f'原因: {html.escape(str(reason))}')
    meta = f' ({"; ".join(detail)})' if detail else ''

    related = [
        f'<a href="#{anchors[action]}">{html.escape(str(action))}</a>'
        for action in item.get('actionIds', [])
        if action in anchors
    ]
    if not related:
        related = _evidence_links(directory, session_prefix, item.get('evidence'), fallback_links)
    refs = f' · {", ".join(related)}' if related else ''
    diff_html = ''
    if badge in ('ASSERT FAIL', 'BLOCKED'):
        diff_html = (
            f'<br><small>预期: <code>{html.escape(_dump_json(item.get("expected")))}</code> · '
            f'实测: <code>{html.escape(_dump_json(item.get("actual")))}</code></small>'
        )
    return f'<li><strong>[{badge}]</strong> {html.escape(str(name))}{meta}{refs}{diff_html}</li>'


def _render_log_cluster(cluster: dict) -> str:
    first = cluster['first']
    last = cluster['last']
    loc = f'{first["file"]}:{first["lineStart"]} (bytes {first["byteOffset"]}..{first["byteOffset"] + first["byteLength"]})'
    if last != first:
        loc += f' ~ 末次 {last["file"]}:{last["lineStart"]}'
    phases = ', '.join(cluster.get('phases', ()))
    return (
        f'<li><strong>[{html.escape(cluster["severity"])}]</strong> '
        f'<code>{html.escape(cluster["clusterId"])}</code> '
        f'({html.escape(cluster["side"])} / {html.escape(cluster["logger"])}, x{cluster["count"]}, 阶段: {html.escape(phases)}) · '
        f'<a href="{quote(first["file"])}">{html.escape(loc)}</a>'
        f'<pre>{html.escape(cluster["sample"])}</pre></li>'
    )


def _render_logs_section(log_scan: dict) -> str:
    parts = ['<section id="logs"><h2>2. 日志异常</h2>']
    if log_scan['crashes']:
        crash_links = ''.join(f'<li><a href="{quote(p)}">{html.escape(p)}</a></li>' for p in log_scan['crashes'])
        parts.append(f'<p class="warn"><strong>发现崩溃报告：</strong></p><ul>{crash_links}</ul>')
    if log_scan['unknownIssues']:
        rows = ''.join(_render_log_cluster(c) for c in log_scan['unknownIssues'])
        parts.append(
            '<p class="warn"><strong>未知 WARN / ERROR（不自动变业务失败，需核查根因）：</strong></p>'
            f'<ul>{rows}</ul>'
        )
    else:
        parts.append('<p>完成分端日志扫描：未命中未知 WARN / ERROR。</p>')

    if log_scan['expectedFixtureWarnings']:
        rows = ''.join(_render_log_cluster(c) for c in log_scan['expectedFixtureWarnings'])
        parts.append(f'<details><summary>预期夹具告警（可核查原文）</summary><ul>{rows}</ul></details>')
    if log_scan['knownEnvNoise']:
        rows = ''.join(_render_log_cluster(c) for c in log_scan['knownEnvNoise'])
        parts.append(f'<details><summary>已知环境噪音（已折叠，未删除）</summary><ul>{rows}</ul></details>')

    rpc = log_scan['rpc']
    if rpc['errors'] or rpc['slowCalls']:
        parts.append(
            f'<details><summary>RPC 异常与慢调用（错误 {len(rpc["errors"])} / 慢调用 {len(rpc["slowCalls"])}）</summary>'
            f'<pre>{html.escape(_dump_json(dict(errors=rpc["errors"], slowCalls=rpc["slowCalls"])))}</pre></details>'
        )
    if log_scan['ticksBehind']:
        parts.append(
            f'<details><summary>服务端落后 Tick 告警（{len(log_scan["ticksBehind"])} 次）</summary>'
            f'<pre>{html.escape(_dump_json(log_scan["ticksBehind"][:20]))}</pre></details>'
        )
    parts.append('</section>')
    return ''.join(parts)


def _render_ui_section(directory: Path, cases: list[dict]) -> str:
    parts = [
        '<section id="ui"><h2>3. 玩家界面</h2>',
        '<p class="note"><strong>人工复核提示：</strong>截图存在或布局字段非空不代表视觉体验合格；'
        '文案可读性、排版美观度与交互易发现性均保持「待人工复核」。</p>',
    ]
    any_ui = False
    for case in cases:
        case_name = case.get('name', 'case')
        session_prefix = Path(case.get('session', ''))
        shots = [s for s in case.get('screenshots', ()) if isinstance(s, dict) and s.get('relative')]
        obs = case.get('observations') if isinstance(case.get('observations'), dict) else {}
        if not shots and not obs:
            continue
        any_ui = True
        parts.append(f'<h3>{html.escape(case_name)}</h3>')
        # 展示结构化 UI 文本与布局观测（清晰区分“完成观测无命中”与“未读到目标”）。
        if obs:
            ui_rows = []
            for label, key in (('初次网格文本/布局问题', 'textAndLayoutIssues'),
                               ('重载后网格文本/布局问题', 'reloadedTextIssues')):
                if key in obs:
                    issues = obs[key]
                    if issues:
                        ui_rows.append(f'<li><strong>[ISSUE]</strong> {label}: <code>{html.escape(_dump_json(issues))}</code></li>')
                    else:
                        ui_rows.append(f'<li><strong>[CLEAN]</strong> {label}: 完成观测，没有命中</li>')
            missing_cards = [
                f'{k} -> {v["missingCard"]}'
                for k, v in obs.items()
                if isinstance(v, dict) and 'missingCard' in v
            ]
            if missing_cards:
                ui_rows.append(f'<li><strong>[MISSING]</strong> 未读到目标卡片: {html.escape(", ".join(missing_cards))}</li>')
            if 'glmContract' in obs:
                ui_rows.append(f'<li><strong>[GLM 契约]</strong> <code>{html.escape(_dump_json(obs["glmContract"]))}</code></li>')
            if ui_rows:
                parts.append(f'<ul>{"".join(ui_rows)}</ul>')
        if shots:
            cards = []
            for shot in shots:
                rel = (session_prefix / shot['relative']).as_posix() if session_prefix != Path('.') else shot['relative']
                if not (directory / rel).is_file() and (directory / shot['relative']).is_file():
                    rel = shot['relative']
                meta = ' · '.join(
                    part for part in (
                        shot.get('screen'),
                        f'{shot["width"]}x{shot["height"]}' if shot.get('width') and shot.get('height') else None,
                        f'frame={shot["frame"]}' if shot.get('frame') is not None else None,
                        '诊断图' if shot.get('diagnostic') else '待人工复核',
                    )
                    if part
                )
                cards.append(
                    f'<figure class="shot"><a href="{quote(rel)}"><img src="{quote(rel)}" alt="{html.escape(rel)}" loading="lazy"></a>'
                    f'<figcaption><a href="{quote(rel)}">{html.escape(Path(rel).name)}</a>'
                    f'<br><small>{html.escape(meta)}</small></figcaption></figure>'
                )
            parts.append(f'<div class="gallery">{"".join(cards)}</div>')
    if not any_ui:
        parts.append('<p>本次运行未涉及客户端界面帧采集。</p>')
    parts.append('</section>')
    return ''.join(parts)


def _render_gaps_section(cases: list[dict], log_scan: dict) -> tuple[str, bool]:
    not_executed = []
    not_covered = []
    interrupted = []
    cleanups = []

    for case in cases:
        name = case.get('name', 'case')
        status = case.get('status')
        if case.get('executed') is False or status == 'skipped':
            not_executed.append(f'{name}: {case.get("reason") or case.get("message") or "未执行"}')
        if status == 'not_covered':
            not_covered.append(f'{name}: {case.get("message") or "未覆盖"}')
        for gap in case.get('coverageGaps') or case.get('incompleteCoverage') or ():
            if isinstance(gap, dict):
                not_covered.append(f'{name} [{gap.get("phase", "")}/{gap.get("id", "")}]: {gap.get("reason", "")}')
        for err_key, err_val in (case.get('sectionErrors') or {}).items():
            interrupted.append(f'{name}/{err_key}: {err_val}')
        if case.get('reportError'):
            interrupted.append(f'{name} reportError: {case["reportError"]}')
        obs = case.get('observations') if isinstance(case.get('observations'), dict) else {}
        for k, v in obs.items():
            if isinstance(v, dict) and 'missingCard' in v:
                interrupted.append(f'{name}/{k}: 未读到目标卡片 {v["missingCard"]}')
        for err in case.get('cleanupErrors') or ():
            cleanups.append(f'{name}: {err}')

    for missing in log_scan.get('missingLogs', ()):
        interrupted.append(f'日志缺失: {missing}')
    for crash in log_scan.get('crashes', ()):
        interrupted.append(f'进程崩溃报告: {crash}')

    has_gaps = bool(not_executed or not_covered or interrupted or cleanups)
    parts = ['<section id="gaps"><h2>4. 缺口</h2>']
    if not has_gaps:
        parts.append('<p>无未执行项、覆盖缺口、证据中断或清理错误。</p>')
    else:
        for heading, items in (
            ('未执行 (skipped)', not_executed),
            ('不可适用 / 未覆盖 (not_covered / blocked)', not_covered),
            ('证据中断 / 目标缺失', interrupted),
            ('清理错误 (cleanupErrors)', cleanups),
        ):
            if items:
                li = ''.join(f'<li>{html.escape(item)}</li>' for item in items)
                parts.append(f'<h3>{heading}</h3><ul>{li}</ul>')
    parts.append('</section>')
    return ''.join(parts), has_gaps


def _write_report(
    directory: Path,
    *,
    title: str,
    exit_code: int,
    primary_file: str,
    cases: list[dict],
    files: list[str],
    bases: list[Path],
    summary: dict | None = None,
):
    skipped_count = sum(case.get('status') in ('skipped', 'not_covered') for case in cases)
    suite = ET.Element(
        'testsuite',
        name=title,
        tests=str(len(cases)),
        failures=str(sum(case.get('status') == 'fail' for case in cases)),
        errors=str(sum(case.get('status') == 'error' for case in cases)),
        skipped=str(skipped_count),
    )
    sections = []
    for case in cases:
        name = f'{case["name"]} [{case["language"]}]' if 'language' in case else case['name']
        duration = case.get('duration', 0)
        surface = case.get('surface', 'probe')
        status = case.get('status', 'error')
        message = case.get('message', '') or case.get('reason', '') or ''
        node = ET.SubElement(suite, 'testcase', name=name, classname=surface, time=str(duration))
        if status == 'fail':
            ET.SubElement(node, 'failure', message=message).text = message
        elif status == 'error':
            ET.SubElement(node, 'error', message=message).text = message
        elif status in ('skipped', 'not_covered'):
            ET.SubElement(node, 'skipped', type=status, message=message).text = message

        session_prefix = Path(case.get('session', ''))
        paths = [shot['relative'] for shot in case.get('screenshots', []) if isinstance(shot, dict) and 'relative' in shot]
        if 'recipeCardManifest' in case:
            paths.append(case['recipeCardManifest'])
        if 'commandLog' in case and isinstance(case['commandLog'], dict) and 'relative' in case['commandLog']:
            paths.append(case['commandLog']['relative'])
        for rel_key in ('relativeResult', 'relativeReport'):
            if case.get(rel_key):
                paths.append(case[rel_key])
        links = ''.join(
            f'<li><a href="{quote((session_prefix / path).as_posix())}">{html.escape(path)}</a></li>'
            for path in dict.fromkeys(paths)
        )

        fallback_links = []
        if case.get('session'):
            manifest_rel = (session_prefix / 'manifest.json').as_posix()
            if (directory / manifest_rel).is_file():
                fallback_links.append(f'<a href="{quote(manifest_rel)}">manifest.json</a>')
        elif (directory / 'manifest.json').is_file():
            fallback_links.append('<a href="manifest.json">manifest.json</a>')
        for path in dict.fromkeys(paths):
            rel = (session_prefix / path).as_posix()
            fallback_links.append(f'<a href="{quote(rel)}">{html.escape(Path(path).name)}</a>')

        actions = _normalize_actions(case.get('actions', []))
        anchors = {action['id']: f'action-{len(sections)}-{index}' for index, action in enumerate(actions)}
        action_rows = ''.join(
            f'<details id="{anchors[action["id"]]}"><summary>{html.escape(action["id"])}</summary>'
            f'<pre>{html.escape(_dump_json(action))}</pre></details>'
            for action in actions
        )
        checks = case.get('checks', [])
        check_rows = [_render_check_item(check, anchors, fallback_links, directory, session_prefix) for check in checks]

        raw_assertions = case.get('assertions', [])
        highlighted_assertions = [
            _render_assertion_item(item, anchors, fallback_links, directory, session_prefix)
            for item in raw_assertions
            if isinstance(item, dict) and (
                item.get('status') in ('fail', 'blocked', 'not_covered', 'skipped')
                or (item.get('status') is None and item.get('passed') is False)
            )
        ]
        if not checks and raw_assertions and not highlighted_assertions:
            highlighted_assertions = [
                _render_assertion_item(item, anchors, fallback_links, directory, session_prefix)
                for item in raw_assertions
                if isinstance(item, dict)
            ]

        extra_meta = []
        if case.get('executed') is False:
            extra_meta.append('<p><strong>未执行 (executed=false)</strong></p>')
        if case.get('primaryStatus'):
            extra_meta.append(
                f'<p>首发判定: <code>{html.escape(str(case["primaryStatus"]))}</code>'
                + (f' — {html.escape(str(case.get("primaryFailure", "")))}' if case.get('primaryFailure') else '')
                + '</p>'
            )
        if case.get('cleanupErrors'):
            cleanup_list = ''.join(f'<li>{html.escape(str(err))}</li>' for err in case['cleanupErrors'])
            extra_meta.append(f'<p>清理错误:</p><ul>{cleanup_list}</ul>')

        assertions_payload = list(checks) + list(raw_assertions)
        phase_line = f'<p>阶段: {html.escape(str(case["phase"]))}</p>' if case.get('phase') else ''
        sections.append(
            f'<article><h3>{html.escape(name)}: {html.escape(status)}</h3>'
            f'{phase_line}<p>{html.escape(message)}</p>{"".join(extra_meta)}<ul>{links}</ul>'
            f'<ul>{"".join(check_rows)}{"".join(highlighted_assertions)}</ul>{action_rows}'
            f'<details><summary>完整断言与检查原始记录</summary>'
            f'<pre>{html.escape(_dump_json(assertions_payload))}</pre></details></article>'
        )

    ET.indent(suite)
    ET.ElementTree(suite).write(directory / 'junit.xml', encoding='utf-8', xml_declaration=True)

    log_scan = scan_run_logs(directory, bases)
    logs_html = _render_logs_section(log_scan)
    ui_html = _render_ui_section(directory, cases)
    gaps_html, has_gaps = _render_gaps_section(cases, log_scan)

    banner = ''
    if exit_code != 0 or has_gaps or log_scan['unknownIssues'] or log_scan['crashes']:
        notes = []
        if exit_code != 0:
            notes.append(f'退出码={exit_code}')
        if has_gaps:
            notes.append('存在未满足项或覆盖缺口（不可结案）')
        if log_scan['crashes']:
            notes.append('存在崩溃报告')
        if any(item['severity'] == 'ERROR' for item in log_scan['unknownIssues']):
            notes.append('日志含未知 ERROR')
        if notes:
            banner = f'<p class="banner"><strong>复核提示：</strong>{html.escape(" · ".join(notes))}</p>'

    summary_block = ''
    if summary is not None:
        summary_block = (
            '<details><summary>运行摘要</summary>'
            f'<pre>{html.escape(_dump_json(summary))}</pre></details>'
        )
    file_links = ''.join(f'<li><a href="{quote(path)}">{html.escape(path)}</a></li>' for path in files)
    (directory / 'index.html').write_text(
        '<!doctype html><meta charset="utf-8">'
        f'<title>{html.escape(title)}</title>'
        '<style>'
        'body{font:15px/1.5 system-ui;max-width:76em;margin:2em auto;padding:0 1em}'
        'pre{white-space:pre-wrap;background:#fafafa;border:1px solid #e5e5e5;padding:.6em;overflow:auto}'
        'section{border-top:2px solid #ccc;padding-top:.6em;margin-top:1.4em}'
        'article{border-top:1px dashed #ddd;padding-top:.5em;margin-top:.8em}'
        'code{background:#f3f3f3;padding:0 .25em}'
        '.banner,.warn{background:#fff3cd;border-left:4px solid #d39e00;padding:.5em .8em}'
        '.note{background:#eef6ff;border-left:4px solid #3b82f6;padding:.5em .8em}'
        '.gallery{display:flex;flex-wrap:wrap;gap:12px}.shot{margin:0;border:1px solid #ddd;padding:6px;max-width:320px}'
        '.shot img{max-width:300px;height:auto;display:block}'
        'nav a{margin-right:1em}'
        '</style>'
        f'<h1>{html.escape(title)}</h1>'
        f'<nav><a href="#results">1. 改动结果</a><a href="#logs">2. 日志异常</a>'
        f'<a href="#ui">3. 玩家界面</a><a href="#gaps">4. 缺口</a><a href="#files">产物索引</a></nav>'
        f'<p><a href="{quote(primary_file)}">原始记录 ({html.escape(primary_file)})</a> · 退出码: <code>{exit_code}</code></p>'
        f'{banner}{summary_block}'
        f'<section id="results"><h2>1. 改动结果</h2>{"".join(sections)}</section>'
        f'{logs_html}{ui_html}{gaps_html}'
        f'<section id="files"><h2>产物索引</h2><ul>{file_links}</ul></section>',
        encoding='utf-8',
        newline='\n',
    )


def render(directory: Path):
    """由 probe-run.json 生成常规回归与素材报告。"""
    record = json.loads((directory / 'probe-run.json').read_text(encoding='utf-8'))
    cases = list(record['cases'])
    cleanup = record.get('cleanupErrors', []) + [error for case in cases for error in case.get('cleanupErrors', [])]
    if cleanup:
        cases.append(dict(
            name='runner-cleanup',
            surface='runner',
            status='error',
            duration=0,
            message='; '.join(cleanup),
            assertions=[],
            screenshots=[],
        ))
    bases = [directory / session['name'] for session in record.get('sessions', []) if session.get('name')]
    files = _collect_files(directory, bases)
    _write_report(
        directory,
        title='neoforge-probes',
        exit_code=record['exitCode'],
        primary_file='probe-run.json',
        cases=cases,
        files=files,
        bases=bases,
    )


def render_subcommand(
    directory: Path,
    *,
    title: str,
    exit_code: int,
    primary_file: str,
    cases: list[dict],
    extra_dirs: list[Path] | None = None,
    summary: dict | None = None,
):
    """为专项探针命令生成统一的四块式 index.html 与规范 junit.xml。"""
    bases = [directory] + [path for path in (extra_dirs or []) if path.is_dir()]
    files = _collect_files(directory, bases)
    _write_report(
        directory,
        title=title,
        exit_code=exit_code,
        primary_file=primary_file,
        cases=cases,
        files=files,
        bases=bases,
        summary=summary,
    )
