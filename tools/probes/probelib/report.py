"""原始记录是唯一判定源，展示报告按已持久化状态派生。"""
import html
import json
from pathlib import Path
from urllib.parse import quote
import xml.etree.ElementTree as ET


def render(directory: Path):
    record = json.loads((directory / 'probe-run.json').read_text(encoding='utf-8'))
    cases = list(record['cases'])
    cleanup = record.get('cleanupErrors', []) + [error for case in cases for error in case.get('cleanupErrors', [])]
    if cleanup:
        cases.append(dict(name='runner-cleanup', surface='runner', status='error', duration=0,
                          message='; '.join(cleanup), assertions=[], screenshots=[]))
    suite = ET.Element('testsuite', name='neoforge-probes', tests=str(len(cases)),
                       failures=str(sum(case['status'] == 'fail' for case in cases)),
                       errors=str(sum(case['status'] == 'error' for case in cases)))
    sections = []
    for case in cases:
        name = f'{case["name"]} [{case["language"]}]' if 'language' in case else case['name']
        node = ET.SubElement(suite, 'testcase', name=name, classname=case['surface'], time=str(case['duration']))
        if case['status'] != 'pass':
            ET.SubElement(node, 'failure' if case['status'] == 'fail' else 'error', message=case['message']).text = case['message']
        paths = [shot['relative'] for shot in case['screenshots']]
        if 'recipeCardManifest' in case:
            paths.append(case['recipeCardManifest'])
        if 'commandLog' in case:
            paths.append(case['commandLog']['relative'])
        links = ''.join(f'<li><a href="{quote((Path(case.get("session", "")) / path).as_posix())}">'
                        f'{html.escape(path)}</a></li>' for path in paths)
        actions = case.get('actions', [])
        anchors = {action['id']: f'action-{len(sections)}-{index}' for index, action in enumerate(actions)}
        action_rows = ''.join(f'<details id="{anchors[action["id"]]}"><summary>{html.escape(action["id"])}</summary>'
                              f'<pre>{html.escape(json.dumps(action, ensure_ascii=False, indent=2))}</pre></details>'
                              for action in actions)
        checks = case.get('checks', [])
        check_links = []
        for check in checks:
            related = [f'<a href="#{anchors[action]}">{html.escape(action)}</a>'
                       for action in check.get('actionIds', [])]
            if related:
                check_links.append(f'<li>{html.escape(check["id"])} · {", ".join(related)}</li>')
        sections.append(f'<section><h2>{html.escape(name)}: {case["status"]}</h2>'
                        f'<p>阶段: {html.escape(case.get("phase", record["phase"]))}</p>'
                        f'<p>{html.escape(case.get("message", ""))}</p><ul>{links}</ul>'
                        f'<ul>{"".join(check_links)}</ul>{action_rows}'
                        f'<pre>{html.escape(json.dumps(checks + case["assertions"], ensure_ascii=False, indent=2))}</pre></section>')
    ET.indent(suite)
    ET.ElementTree(suite).write(directory / 'junit.xml', encoding='utf-8', xml_declaration=True)
    files = [path.name for path in sorted(directory.glob('*.log'))]
    for session in record.get('sessions', []):
        if session.get('manifest'):
            files.append(session['manifest'])
        files.extend(path.relative_to(directory).as_posix()
                     for path in sorted((directory / session['name']).glob('*.log')))
    (directory / 'index.html').write_text('<!doctype html><meta charset="utf-8"><title>NeoForge probes</title>'
        '<style>body{font:16px system-ui;max-width:70em;margin:2em auto}pre{white-space:pre-wrap}section{border-top:1px solid #ccc}</style>'
        '<h1>NeoForge probes</h1><p><a href="probe-run.json">原始记录</a></p>'
        + '<p>退出码: ' + str(record['exitCode']) + '</p><ul>'
        + ''.join(f'<li><a href="{quote(path)}">{html.escape(path)}</a></li>' for path in files)
        + '</ul>' + ''.join(sections), encoding='utf-8')
