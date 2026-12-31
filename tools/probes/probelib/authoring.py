"""离线创建探针源码，草稿由静态门禁识别。"""
import argparse
import json
from pathlib import Path

from .definition import PROBE_ID, PROBES_ROOT
from .selection import CASES, CASE_DIR


PRESETS = ('server', 'client-server', 'journal-ui', 'command', 'asset', 'loot-scenario')
SCRIPT_PLACEHOLDER = "throw new Error('未填写探针观察逻辑');"


def _python_template(name, preset, script):
    imports = ['from .cases import Case', 'from .verdicts import Check']
    symbols = ['probe']
    options = []
    setup = []
    action = 'actual = ...'
    frames = ''
    screenshot = ''
    needs = ''
    if preset == 'journal-ui':
        imports.append('from .journal_scenes import JOURNAL_UI, ensure_scanned_table, select_probe_table')
        needs = 'JOURNAL_UI'
        options.extend(("surface='gui'", "suites=('journal-ui',)"))
        setup.extend(('ensure_scanned_table(case)', 'select_probe_table(case)'))
    elif preset in ('client-server', 'asset'):
        symbols.append('CLIENT_SERVER')
        needs = 'CLIENT_SERVER'
        if preset == 'asset':
            options.extend(("surface='gui'", 'asset=True'))
    elif preset == 'command':
        symbols.append('LaunchNeeds')
        needs = 'LaunchNeeds(autojs=())'
        action = "case.commands(...)\n        actual = ..."

    if preset in ('journal-ui', 'asset'):
        frames = f", frames=('{name}',)"
        screenshot = f"\n        case.screenshot('{name}')"
    if script:
        side = 'server' if preset == 'server' else 'client'
        symbols.append('ScriptModule')
        module = f"ScriptModule('{side}', '{script.relative_to(PROBES_ROOT).as_posix()}')"
        if needs:
            imports.insert(0, 'from dataclasses import replace')
            needs = f'replace({needs}, modules=({module},))'
        else:
            symbols.append('LaunchNeeds')
            needs = f'LaunchNeeds(modules=({module},))'
        action = f"actual = case.action('{side}', 'Probe.{name}()')"
    if needs:
        options.insert(0, f'needs={needs}')
    imports.append(f"from .definition import {', '.join(sorted(symbols))}")
    header = '\n'.join(sorted(imports, key=lambda line: (line.startswith('from .'), line)))
    parameters = ''.join(f'\n    {option},' for option in options)
    prepare = ''.join(f'\n    {statement}' for statement in setup)
    return f"""{header}


RESULT = Check('{name.replace('_', '-')}-result', basis='...', source='...')


@probe(
    '{name.replace('_', '-')}', purpose='...',
    required=(RESULT,),{parameters}
)
def run_{name}(case: Case):
    expected = ...{prepare}
    with case.step(RESULT{frames}):
        {action}{screenshot}
    case.check(RESULT, actual, expected)
"""


def create(argv):
    parser = argparse.ArgumentParser(prog='run.py new', description=__doc__)
    parser.add_argument('id')
    parser.add_argument('--preset', choices=PRESETS, required=True)
    parser.add_argument('--with-script', action='store_true', help='为当前用例创建专用 AutoJS 模块')
    args = parser.parse_args(argv)
    if not PROBE_ID.fullmatch(args.id):
        parser.error('用例 ID 使用小写字母开头，以短横线分隔字母和数字')
    if args.with_script and args.preset in ('command', 'loot-scenario'):
        parser.error('命令日志和数据场景使用固定的脚本装配规则')

    files: dict[Path, str] = {}
    if args.preset == 'loot-scenario':
        from loot_injection.scenarios import SCENARIO_DIR
        scene = {'$schema': '../scenario.schema.json', 'launch': {}, 'tables': {}}
        files[SCENARIO_DIR / f'{args.id}.json'] = json.dumps(scene, indent=2) + '\n'
    else:
        if args.id in CASES:
            parser.error(f'{args.id} 已在 {CASES[args.id].location} 定义')
        name = args.id.replace('-', '_')
        script = PROBES_ROOT / 'scripts' / f'{name}.js' if args.with_script else None
        files[CASE_DIR / f'{name}_cases.py'] = _python_template(name, args.preset, script)
        if script:
            files[script] = f"Probe.{name} = function() {{\n    {SCRIPT_PLACEHOLDER}\n}};\n"

    for path in files:
        if path.exists():
            parser.error(f'文件已存在 {path}')
    for path, source in files.items():
        with path.open('x', encoding='utf-8', newline='\n') as output:
            output.write(source)
        print(path)
    return 0
