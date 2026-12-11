"""原始记录是唯一判定源，展示报告按已持久化状态派生。"""
import html
import json
from pathlib import Path
from urllib.parse import quote
import xml.etree.ElementTree as ET


_SESSION_PATTERNS = (
    'manifest.json',
    '*.log',
    '*.jsonl',
    'probe-contracts.json',
    'spark-summary.txt',
    'spark-metrics.json',
    'server-shutdown-jstack.txt',
    '*.sparkprofile',
    '*.png',
)

_ROOT_EXTRA_PATTERNS = (
    'result.json',
    'benchmark.json',
    'tooltip-report.json',
    'tooltip-report.md',
    'client-assertions.json',
    'observation-*-server.json',
)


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
    for base in bases:
        if not base.is_dir():
            continue
        for pattern in _SESSION_PATTERNS:
            for path in sorted(base.glob(pattern)):
                add(path)
        spark_dir = base / 'server/config/spark'
        if spark_dir.is_dir():
            for path in sorted(spark_dir.glob('*.sparkprofile')):
                add(path)
    return collected


def _render_check_item(check: dict, anchors: dict[str, str], fallback_links: list[str]) -> str:
    passed = check.get('passed')
    badge = 'PASS' if passed is True else ('FAIL' if passed is False else 'INFO')
    related = [f'<a href="#{anchors[action]}">{html.escape(action)}</a>'
               for action in check.get('actionIds', []) if action in anchors]
    if not related:
        related = fallback_links
    refs = f' · {", ".join(related)}' if related else ''
    detail = []
    if basis := check.get('basis'):
        detail.append(f'依据: {html.escape(str(basis))}')
    if source := check.get('source'):
        detail.append(f'来源: {html.escape(str(source))}')
    meta = f' ({"; ".join(detail)})' if detail else ''
    return f'<li><strong>[{badge}]</strong> {html.escape(str(check.get("id", "check")))}{meta}{refs}</li>'


def _write_report(
    directory: Path,
    *,
    title: str,
    exit_code: int,
    primary_file: str,
    cases: list[dict],
    files: list[str],
    summary: dict | None = None,
):
    suite = ET.Element(
        'testsuite',
        name=title,
        tests=str(len(cases)),
        failures=str(sum(case.get('status') == 'fail' for case in cases)),
        errors=str(sum(case.get('status') == 'error' for case in cases)),
    )
    sections = []
    for case in cases:
        name = f'{case["name"]} [{case["language"]}]' if 'language' in case else case['name']
        duration = case.get('duration', 0)
        surface = case.get('surface', 'probe')
        status = case.get('status', 'error')
        message = case.get('message', '') or ''
        node = ET.SubElement(suite, 'testcase', name=name, classname=surface, time=str(duration))
        if status != 'pass':
            ET.SubElement(node, 'failure' if status == 'fail' else 'error', message=message).text = message

        session_prefix = Path(case.get('session', ''))
        paths = [shot['relative'] for shot in case.get('screenshots', []) if 'relative' in shot]
        if 'recipeCardManifest' in case:
            paths.append(case['recipeCardManifest'])
        if 'commandLog' in case:
            paths.append(case['commandLog']['relative'])
        links = ''.join(
            f'<li><a href="{quote((session_prefix / path).as_posix())}">{html.escape(path)}</a></li>'
            for path in paths
        )

        fallback_links = []
        if case.get('session'):
            manifest_rel = (session_prefix / 'manifest.json').as_posix()
            if (directory / manifest_rel).is_file():
                fallback_links.append(f'<a href="{quote(manifest_rel)}">manifest.json</a>')
        elif (directory / 'manifest.json').is_file():
            fallback_links.append('<a href="manifest.json">manifest.json</a>')
        for path in paths[:2]:
            rel = (session_prefix / path).as_posix()
            fallback_links.append(f'<a href="{quote(rel)}">{html.escape(Path(path).name)}</a>')

        actions = case.get('actions', [])
        anchors = {action['id']: f'action-{len(sections)}-{index}' for index, action in enumerate(actions)}
        action_rows = ''.join(
            f'<details id="{anchors[action["id"]]}"><summary>{html.escape(action["id"])}</summary>'
            f'<pre>{html.escape(json.dumps(action, ensure_ascii=False, indent=2))}</pre></details>'
            for action in actions
        )
        checks = case.get('checks', [])
        check_rows = [_render_check_item(check, anchors, fallback_links) for check in checks]
        failed_assertions = [
            f'<li><strong>[ASSERT FAIL]</strong> {html.escape(str(item.get("label", "")))}'
            + (f' · {", ".join(fallback_links)}' if fallback_links else '')
            + '</li>'
            for item in case.get('assertions', [])
            if item.get('passed') is False
        ]
        assertions_payload = checks + case.get('assertions', [])
        phase_line = f'<p>阶段: {html.escape(str(case["phase"]))}</p>' if case.get('phase') else ''
        sections.append(
            f'<section><h2>{html.escape(name)}: {html.escape(status)}</h2>'
            f'{phase_line}<p>{html.escape(message)}</p><ul>{links}</ul>'
            f'<ul>{"".join(check_rows)}{"".join(failed_assertions)}</ul>{action_rows}'
            f'<pre>{html.escape(json.dumps(assertions_payload, ensure_ascii=False, indent=2))}</pre></section>'
        )

    ET.indent(suite)
    ET.ElementTree(suite).write(directory / 'junit.xml', encoding='utf-8', xml_declaration=True)

    summary_block = ''
    if summary is not None:
        summary_block = (
            '<details><summary>运行摘要</summary>'
            f'<pre>{html.escape(json.dumps(summary, ensure_ascii=False, indent=2))}</pre></details>'
        )
    file_links = ''.join(f'<li><a href="{quote(path)}">{html.escape(path)}</a></li>' for path in files)
    (directory / 'index.html').write_text(
        '<!doctype html><meta charset="utf-8">'
        f'<title>{html.escape(title)}</title>'
        '<style>body{font:16px system-ui;max-width:70em;margin:2em auto}pre{white-space:pre-wrap}section{border-top:1px solid #ccc}</style>'
        f'<h1>{html.escape(title)}</h1>'
        f'<p><a href="{quote(primary_file)}">原始记录 ({html.escape(primary_file)})</a></p>'
        f'<p>退出码: {exit_code}</p>{summary_block}<ul>{file_links}</ul>' + ''.join(sections),
        encoding='utf-8',
    )


def render(directory: Path):
    """由 probe-run.json 生成常规回归与素材报告。"""
    record = json.loads((directory / 'probe-run.json').read_text(encoding='utf-8'))
    cases = list(record['cases'])
    cleanup = record.get('cleanupErrors', []) + [error for case in cases for error in case.get('cleanupErrors', [])]
    if cleanup:
        cases.append(dict(name='runner-cleanup', surface='runner', status='error', duration=0,
                          message='; '.join(cleanup), assertions=[], screenshots=[]))
    bases = [directory / session['name'] for session in record.get('sessions', []) if session.get('name')]
    files = _collect_files(directory, bases)
    _write_report(
        directory,
        title='neoforge-probes',
        exit_code=record['exitCode'],
        primary_file='probe-run.json',
        cases=cases,
        files=files,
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
    """为专项探针命令生成统一的 index.html 与 junit.xml。"""
    bases = [directory] + [path for path in (extra_dirs or []) if path.is_dir()]
    files = _collect_files(directory, bases)
    _write_report(
        directory,
        title=title,
        exit_code=exit_code,
        primary_file=primary_file,
        cases=cases,
        files=files,
        summary=summary,
    )
