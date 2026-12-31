"""原始记录是唯一判定源，展示报告按已持久化状态派生为固定四块首页与规范 JUnit XML。"""
import html
import json
from pathlib import Path
from typing import Any
from urllib.parse import quote
import xml.etree.ElementTree as ET

from .evidence import RunEvidence, observations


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
    'batch.json',
    'benchmark.json',
    'tooltip-report.json',
    'tooltip-report.md',
    'observation-*-server.json',
)


def _dump_json(value: Any) -> str:
    return json.dumps(value, ensure_ascii=False, indent=2, allow_nan=False)


def _collect_files(directory: Path, bases: list[Path]) -> list[str]:
    collected = []
    seen = set()

    def add(path: Path, base: Path):
        if not path.resolve().is_relative_to(base.resolve()) or not path.is_file():
            return
        rel = path.relative_to(directory).as_posix()
        if rel not in seen:
            seen.add(rel)
            collected.append(rel)

    for pattern in (*_SESSION_PATTERNS, *_ROOT_EXTRA_PATTERNS):
        for path in sorted(directory.glob(pattern)):
            add(path, directory)
    screenshots_dir = directory / 'screenshots'
    if screenshots_dir.resolve().is_relative_to(directory.resolve()) and screenshots_dir.is_dir():
        for path in sorted(screenshots_dir.rglob('*.png')):
            add(path, directory)
    for base in (directory, *bases):
        if not base.is_dir():
            continue
        if base != directory:
            for pattern in _SESSION_PATTERNS:
                for path in sorted(base.glob(pattern)):
                    add(path, base)
        for side in ('server', 'client'):
            crash_dir = base / side / 'crash-reports'
            if crash_dir.resolve().is_relative_to(base.resolve()) and crash_dir.is_dir():
                for path in sorted(crash_dir.glob('crash-*.txt')):
                    add(path, base)
        spark_dir = base / 'server/config/spark'
        if spark_dir.resolve().is_relative_to(base.resolve()) and spark_dir.is_dir():
            for path in sorted(spark_dir.glob('*.sparkprofile')):
                add(path, base)
    return collected


def _link(path: str) -> str:
    return f'<a href="{quote(path)}">{html.escape(path)}</a>'


def _render_observation(item: dict, anchors: dict[str, str], anchor: str) -> str:
    related = [f'<a href="#{anchors[action]}">{html.escape(action)}</a>'
               for action in item.get('actionIds', ()) if action in anchors]
    related.extend(_link(path) for path in item['evidence'])
    refs = f' · {", ".join(related)}' if related else ''
    fields = {'phase': '阶段', 'generation': '代次', 'table': '表', 'basis': '依据', 'source': '来源', 'reason': '原因'}
    details = [f'{label}: {html.escape(str(item[key]))}' for key, label in fields.items() if item.get(key) not in (None, '')]
    meta = f' ({"; ".join(details)})' if details else ''
    diff = (
        f'<br><small>预期: <code>{html.escape(_dump_json(item.get("expected")))}</code> · '
        f'实测: <code>{html.escape(_dump_json(item.get("actual")))}</code></small>'
    )
    for field, label in (('observation', '实际读回'), ('sample', '样本输出')):
        if field in item:
            diff += f'<details><summary>{label}</summary><pre>{html.escape(_dump_json(item[field]))}</pre></details>'
    badge = html.escape(item['status'].upper())
    return f'<li id="{anchor}"><strong>[{badge}]</strong> {html.escape(item["id"])}{meta}{refs}{diff}</li>'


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
        f'<pre>{html.escape(cluster["sample"])}</pre>'
        f'<details><summary>全部位置</summary><pre>{html.escape(_dump_json(cluster["locations"]))}</pre></details></li>'
    )


def _render_logs_section(log_scan: dict) -> str:
    parts = ['<section id="logs"><h2>2. 日志异常</h2>']
    if log_scan.get('copies'):
        rows = ''.join(f'<li>{_link(copy)} → {_link(source)}</li>' for copy, source in log_scan['copies'].items())
        parts.append(f'<details><summary>同档副本与进程原件</summary><ul>{rows}</ul></details>')
    if log_scan['shutdownJstacks']:
        parts.append('<p>停机线程栈：' + ' · '.join(map(_link, log_scan['shutdownJstacks'])) + '</p>')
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


def _render_ui_section(run: RunEvidence) -> str:
    parts = ['<section id="ui"><h2>3. 玩家界面</h2>']
    parts.append('<p>逐张打开原图核对实际输入和所见，诊断图仅用于排查。</p>')
    for case in run.cases:
        case_name = case['name']
        findings = case['findings']
        if case.get('framePolicy') == 'text-only':
            parts.append('<p>仅采集 Tooltip 文本，未审画面。</p>')
        if findings:
            parts.append(f'<h3>{html.escape(case_name)}</h3>')
            rows = []
            for finding in findings:
                severity = html.escape(str(finding.get('severity', 'info')).upper())
                identifier = html.escape(str(finding.get('id', 'finding')))
                message = html.escape(str(finding.get('message', '')))
                data = finding.get('data')
                detail = ''
                if data not in (None, {}, []):
                    detail = f'<details><summary>发现项数据</summary><pre>{html.escape(_dump_json(data))}</pre></details>'
                rows.append(f'<li><strong>[{severity}]</strong> <code>{identifier}</code> {message}{detail}</li>')
            parts.append(f'<ul>{"".join(rows)}</ul>')
    for purpose, heading in (('acceptance', '验收原图'), ('asset', '素材原图'), ('diagnostic', '诊断原图')):
        shots = [shot for shot in run.screenshots if shot['purpose'] == purpose]
        if shots:
            parts.append(f'<h3>{heading}</h3>')
            cards = []
            for shot in shots:
                rel = shot['relative']
                if not shot['available']:
                    cards.append(f'<p class="warn">缺少原图：{html.escape(rel)}</p>')
                    continue
                meta = ' · '.join(str(part) for part in (
                    shot['case'], shot['language'], shot['source'], shot.get('stepId'), shot.get('screen'),
                    shot.get('scene'), shot.get('toastState'), shot.get('sampleId'),
                    f'{shot["width"]}x{shot["height"]}' if shot.get('width') and shot.get('height') else None,
                    f'frame={shot["frame"]}' if shot.get('frame') is not None else None,
                ) if part)
                cards.append(
                    f'<figure class="shot"><a href="{quote(rel)}"><img src="{quote(rel)}" alt="{html.escape(rel)}" loading="lazy"></a>'
                    f'<figcaption><a href="{quote(rel)}">{html.escape(rel)}</a>'
                    f'<br><small>{html.escape(meta)}</small></figcaption></figure>'
                )
            parts.append(f'<div class="gallery">{"".join(cards)}</div>')
    if not run.screenshots:
        parts.append('<p>未找到登记或落盘的原图。</p>')
    parts.append('</section>')
    return ''.join(parts)


def _render_gaps_section(review: dict, record: dict) -> str:
    parts = ['<section id="gaps"><h2>4. 缺口</h2>']
    for heading, items in (('未执行、未覆盖或证据中断', review['gaps']), ('清理错误', record.get('cleanupErrors', ()))):
        if items:
            rows = ''.join(f'<li>{html.escape(item)}</li>' for item in items)
            parts.append(f'<h3>{heading}</h3><ul>{rows}</ul>')
    if len(parts) == 1:
        parts.append('<p>无证据缺口或清理错误。</p>')
    return ''.join(parts) + '</section>'


def write_junit(run: RunEvidence):
    cases = run.cases
    title = run.record['publication']['title']
    suite = ET.Element('testsuite', name=title)
    for case in cases:
        name = f'{case["name"]} [{case["language"]}]' if 'language' in case else case['name']
        duration = case.get('duration', 0)
        surface = case.get('surface', 'probe')
        status = case['status']
        message = case['message']
        node = ET.SubElement(suite, 'testcase', name=name, classname=surface, time=str(duration))
        if status == 'fail':
            ET.SubElement(node, 'failure', message=message).text = message
        elif status in ('skipped', 'not_covered'):
            ET.SubElement(node, 'skipped', type=status, message=message).text = message
        elif status not in ('pass', 'sampled'):
            reason = message or f'用例未生成完整终态: {status}'
            ET.SubElement(node, 'error', message=reason).text = reason
    if errors := run.record.get('cleanupErrors'):
        node = ET.SubElement(suite, 'testcase', name='cleanup', classname='runtime')
        ET.SubElement(node, 'error', type='cleanup', message='资源回收失败').text = '\n'.join(errors)
    publication_error = run.record.get('reportError')
    failed = run.record['status'] == 'error' or run.record.get('interrupted')
    if publication_error or (failed and not suite.findall('testcase/error')):
        node = ET.SubElement(suite, 'testcase', name='execution', classname='runtime')
        message = publication_error or run.record.get('failure') or '运行中断或未完成'
        ET.SubElement(node, 'error', message=message)
    suite.set('tests', str(len(suite)))
    for field, tag in (('failures', 'failure'), ('errors', 'error'), ('skipped', 'skipped')):
        suite.set(field, str(len(suite.findall(f'testcase/{tag}'))))
    ET.indent(suite)
    ET.ElementTree(suite).write(run.directory / 'junit.xml', encoding='utf-8', xml_declaration=True)


def render_html(run: RunEvidence, review: dict, *, pending_junit=False):
    """从当前证据视图重绘首页，不修改主记录和 JUnit。"""
    directory, primary_file, record = run.directory, run.filename, run.record
    publication = record.get('publication', {})
    title = publication.get('title', directory.name)
    summary = publication.get('summary')
    exit_code = record.get('exitCode')
    files = _collect_files(directory, run.bases)
    if pending_junit and 'junit.xml' not in files:
        files.append('junit.xml')
    sections = []
    for case in run.cases:
        scope = dict.fromkeys((case['session'], case['name'], case.get('language')))
        name = '/'.join(filter(None, scope))
        status, message = case['status'], case['message']
        paths = [shot['relative'] for shot in case['screenshots'] if shot['available']]
        paths.extend(item['path'] for item in case['artifacts'])
        paths.extend(case.get('links', ()))
        links = ''.join(f'<li>{_link(path)}</li>' for path in dict.fromkeys(paths))
        actions = case['actions'].values()
        anchors = {action['id']: f'action-{len(sections)}-{index}' for index, action in enumerate(actions)}
        action_rows = ''.join(
            f'<details id="{anchors[action["id"]]}"><summary>{html.escape(action["id"])}</summary>'
            f'<pre>{html.escape(_dump_json(action))}</pre></details>'
            for action in actions
        )
        rows = []
        refs = {}
        for index, (ref, item) in enumerate(observations(case)):
            anchor = f'observation-{len(sections)}-{index}'
            refs[ref] = f'<a href="#{anchor}">{html.escape(ref)}</a>'
            rows.append(_render_observation(item, anchors, anchor))

        extra_meta = []
        if case['scenarioLogs']:
            windows = html.escape(_dump_json(case['scenarioLogs']))
            extra_meta.append(f'<details><summary>场景日志窗口</summary><pre>{windows}</pre></details>')
        for step in case['steps']:
            related = [f'<a href="#{anchors[action]}">{html.escape(action)}</a>'
                       for action in step['actions'] if action in anchors]
            related.extend(refs[key] for key in step['observations'])
            details = {key: value for key, value in step.items() if key not in (
                'id', 'label', 'actions', 'observations', 'checks') and value != []}
            gaps = [gap for gap in case.get('coverageGaps', ()) if gap.get('stepId') == step['id']]
            if gaps:
                details['coverageGaps'] = gaps
            extra_meta.append(
                f'<details><summary>{html.escape(step["id"])} · {html.escape(step["label"])}</summary>'
                f'{" · ".join(related)}<pre>{html.escape(_dump_json(details))}</pre></details>'
            )
        if case.get('executed') is False:
            extra_meta.append('<p><strong>未执行 (executed=false)</strong></p>')
        if case.get('primaryStatus') and run.filename in ('probe-run.json', 'batch.json'):
            extra_meta.append(
                f'<p>首发判定: <code>{html.escape(str(case["primaryStatus"]))}</code>'
                + (f' — {html.escape(str(case.get("primaryFailure", "")))}' if case.get('primaryFailure') else '')
                + '</p>'
            )

        phase_line = f'<p>阶段: {html.escape(str(case["phase"]))}</p>' if case.get('phase') else ''
        sections.append(
            f'<article><h3>{html.escape(name)}: {html.escape(status)}</h3>'
            f'<p>执行：{html.escape(case.get("execution", "未发布"))} · 机械检查：{html.escape(case.get("mechanical", "未发布"))}</p>'
            f'{phase_line}<p>{html.escape(message)}</p>{"".join(extra_meta)}<ul>{links}</ul>'
            f'<ul>{"".join(rows)}</ul>{action_rows}</article>'
        )

    logs_html = _render_logs_section(run.logs)
    ui_html = _render_ui_section(run)
    gaps_html = _render_gaps_section(review, record)
    evidence = html.escape(_dump_json(run.sessions))
    decisions = {key: value for key, value in review.items() if key not in ('status', 'integrity', 'gaps') and value}
    acceptable = review['status'] == 'accepted'
    banner = (
        f'<p class="note">执行：{html.escape(record.get("execution", "未发布"))} · 机械检查：{html.escape(record.get("mechanical", "未发布"))} · '
        f'完整性：{html.escape(review["integrity"])} · 复核：<strong>{html.escape(review["status"])}</strong> · 可验收：{acceptable}</p>'
    )
    banner += f'<details open><summary>复核结论与证据</summary><pre>{html.escape(_dump_json(decisions))}</pre></details>'
    banner += f'<details><summary>会话、通知与进程尾段</summary><pre>{evidence}</pre></details>'
    if record.get('primaryStatus'):
        banner += (f'<p>首发判定：{html.escape(record["primaryStatus"])} · '
                   f'{html.escape(record.get("primaryFailure", ""))}</p>')

    summary_block = ''
    if summary is not None:
        summary_block = (
            '<details><summary>运行摘要</summary>'
            f'<pre>{html.escape(_dump_json(summary))}</pre></details>'
        )
    file_links = ''.join(f'<li><a href="{quote(path)}">{html.escape(path)}</a></li>' for path in files)
    temporary = directory / '.index.html.tmp'
    temporary.write_text(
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
        f'<nav><a href="#results">1. 实机输入与机械检查</a><a href="#logs">2. 日志异常</a>'
        f'<a href="#ui">3. 玩家界面</a><a href="#gaps">4. 缺口</a><a href="#files">产物索引</a></nav>'
        f'<p><a href="{quote(primary_file)}">原始记录 ({html.escape(primary_file)})</a> · 退出码: <code>{exit_code}</code></p>'
        f'{banner}{summary_block}'
        f'<section id="results"><h2>1. 实机输入与机械检查</h2>{"".join(sections)}</section>'
        f'{logs_html}{ui_html}{gaps_html}'
        f'<section id="files"><h2>产物索引</h2><ul>{file_links}</ul></section>',
        encoding='utf-8',
        newline='\n',
    )
    temporary.replace(directory / 'index.html')
