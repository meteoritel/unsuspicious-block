"""核对 Rhino 的宿主调用边界、桥接导出操作、场景登记与探针契约闭环。"""
import ast
from collections import defaultdict
import json
from pathlib import Path
import re
import sys

from .checks import Finding
from .java_references import Source
from toolslib.repo import repository_files


PROBES = Path('tools/probes')
BRIDGE_JAVA = PROBES / 'bridge/src/main/java'
JAVA_ROOTS = (
    Path('common/src/main/java'),
    Path('neoforge/src/main/java'),
    BRIDGE_JAVA,
    PROBES / 'loot_injection/fixture/src/main/java',
)
HOST_PREFIX = 'com.meteorite.unsuspiciousblock.'
LOCAL_PREFIXES = (HOST_PREFIX, 'com.meteorite.tools.')
# tools/probes/loot_injection/ 顶层非场景辅助 JSON 白名单。
NON_SCENARIO_JSON_ALLOWLIST = frozenset({'archaion-map.json'})

LOADER = r'\b(?:(?:Probe|this)\s*\.\s*type|Java\s*\.\s*loadClass)\s*\('
LOAD = re.compile(LOADER + r'''\s*(['"])([\w.$]+)\1\s*\)''')
FORBIDDEN_JS_LOADERS = re.compile(r'\b(?:Java\s*\.\s*type|Packages\s*\.\s*com|Class\s*\.\s*forName)\b')
DECLARATION = re.compile(
    r'\b(?P<visibility>public|protected|private)\s+'
    r'(?P<head>[^;{}=()]+?)\((?P<parameters>[^(){};]*)\)\s*'
    r'(?:throws\s+[\w.,\s]+)?(?=[{;])'
)
RECORD = re.compile(r'\b(?P<visibility>public|protected|private)?\s*record\s+([\w$]+)\s*\(([^(){};]*)\)[^{]*\{')
FIELD = re.compile(r'\b(?P<visibility>public|protected|private)\s+([^;{}=()]+?)\s*(?=[=;])')
ANNOTATION = re.compile(r'@[\w.]+(?:\([^)]*\))?\s*')
MODIFIERS = {'abstract', 'default', 'final', 'native', 'static', 'synchronized', 'transient', 'volatile'}
JS_PARTS = re.compile(
    r'''(?P<comment>/\*[\s\S]*?\*/|//[^\n]*)'''
    r'''|(?P<string>"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|`(?:\\.|[^`\\])*`)'''
)
SELF_SUMMARY_PATTERN = re.compile(r'passed\s*=\s*bool\(\s*(?:result|record)\.get\(\s*[\'\"]passed[\'\"]\s*\)\s*\)')


def _js_string_spans(content: str) -> list[tuple[int, int]]:
    return [(match.start(), match.end()) for match in JS_PARTS.finditer(content) if match.lastgroup == 'string']


def _inside_js_string(index: int, spans: list[tuple[int, int]]) -> bool:
    return any(start <= index < end for start, end in spans)


def _mask_js_comments(content: str) -> str:
    return JS_PARTS.sub(lambda match: ' ' * len(match[0]) if match.lastgroup == 'comment' else match[0], content)

def erase_generics(text: str) -> str:
    parts = []
    depth = 0
    for token in text:
        if token == '<':
            depth += 1
        elif token == '>':
            depth -= 1
        elif depth == 0:
            parts.append(token)
    return ''.join(parts)


def erased_type(text: str) -> str:
    return ''.join(erase_generics(text).split()).replace('...', '[]')


def parameters(text: str) -> tuple[tuple[str, str], ...]:
    plain = erase_generics(ANNOTATION.sub('', text))
    return tuple((erased_type(value.removeprefix('final ')), name)
                 for part in plain.split(',') if part.strip()
                 for value, name in (part.strip().rsplit(None, 1),))


def members(source: Source, owner: str) -> set[tuple[str, str, tuple[str, ...], str]]:
    result = set()
    simple = owner.rsplit('.', 1)[-1]
    opening = next(begin for begin, _, name in source.types if name == owner)
    for match in DECLARATION.finditer(source.code):
        if source.owner_at(match.start()) != owner or match['visibility'] != 'public':
            continue
        head = ANNOTATION.sub('', match['head']).split()
        name = head[-1]
        args = tuple(value for value, _ in parameters(match['parameters']))
        if 'record' in head:
            continue
        if name == simple:
            result.add(('new', '', args, ''))
        else:
            kind = 'static' if 'static' in head else 'method'
            returns = erased_type(' '.join(word for word in head[:-1] if word not in MODIFIERS))
            result.add((kind, name, args, returns))
    for match in RECORD.finditer(source.code):
        if match[2] != simple or match.end() - 1 != opening:
            continue
        if match['visibility'] not in ('public', None):
            continue
        values = parameters(match[3])
        result.add(('new', '', tuple(value for value, _ in values), ''))
        result.update(('method', name, (), value) for value, name in values)
    for match in FIELD.finditer(source.code):
        if source.owner_at(match.start()) != owner or match['visibility'] != 'public':
            continue
        head = ANNOTATION.sub('', match[2]).split()
        name = head[-1]
        value = erased_type(' '.join(word for word in head[:-1] if word not in MODIFIERS))
        result.add(('field', name, (), value))
    return result


def check(root: Path) -> list[Finding]:
    files = repository_files(root)
    declarations = defaultdict(list)
    sources_by_path = {}
    for path in files:
        relative = path.relative_to(root)
        if path.suffix != '.java' or not any(relative.is_relative_to(base) for base in JAVA_ROOTS):
            continue
        source = Source.read(path, root)
        sources_by_path[path] = source
        for _, _, name in source.types:
            declarations[name].append(source)

    findings = []
    for path in files:
        relative = path.relative_to(root)
        if not relative.is_relative_to(PROBES) or path.suffix not in ('.js', '.py'):
            continue
        content = path.read_text(encoding='utf-8-sig')
        loads = []
        if path.suffix == '.py':
            try:
                tree = ast.parse(content)
            except SyntaxError as error:
                findings.append(Finding(relative.as_posix(), 'probe.python.syntax', error.msg, error.lineno))
                continue
            for node in ast.walk(tree):
                if isinstance(node, ast.Constant) and isinstance(node.value, str):
                    loads.extend((match[2], node.lineno + node.value.count('\n', 0, match.start()))
                                 for match in LOAD.finditer(node.value))
            for match in SELF_SUMMARY_PATTERN.finditer(content):
                line = content.count('\n', 0, match.start()) + 1
                findings.append(Finding(relative.as_posix(), 'probe.antipattern.self_summary',
                                        '禁止用 bool(result.get("passed")) 构造自证汇总检查项', line))
        if path.suffix == '.js':
            commentless = _mask_js_comments(content)
            string_spans = _js_string_spans(content)
            for match in LOAD.finditer(commentless):
                if _inside_js_string(match.start(), string_spans):
                    continue
                loads.append((match[2], content.count('\n', 0, match.start()) + 1))
            stripped = _blank_js_literals(content)
            for match in FORBIDDEN_JS_LOADERS.finditer(stripped):
                line = content.count('\n', 0, match.start()) + 1
                findings.append(Finding(relative.as_posix(), 'probe.java.loader',
                                        f'须统一使用 Probe.type / Java.loadClass，禁止 {match[0]}', line))
        for name, location in loads:
            if name.startswith(LOCAL_PREFIXES) and name.replace('$', '.') not in declarations:
                findings.append(Finding(relative.as_posix(), 'probe.java.type', f'找不到仓内类：{name}', location))
            if name.startswith(HOST_PREFIX):
                findings.append(Finding(relative.as_posix(), 'probe.java.host',
                                        f'宿主调用须经 Java 探针适配器：{name}', location))
    findings.extend(_check_environment_schema(root))
    findings.extend(_check_scenario_registry(root))
    findings.extend(_check_datapack_modifiers(root))
    findings.extend(_check_catalog(root))
    findings.extend(_check_script_surface(root))
    findings.extend(_check_bridge_operations(root, sources_by_path))
    return findings


def _check_environment_schema(root: Path) -> list[Finding]:
    env_path = root / PROBES / 'probelib/environment.py'
    example_path = root / PROBES / 'config.example.json'
    if not env_path.is_file() or not example_path.is_file():
        return []
    tree = ast.parse(env_path.read_text(encoding='utf-8-sig'))
    declared = set()
    for node in tree.body:
        if isinstance(node, ast.ClassDef) and node.name == 'ProbeEnvironment':
            declared = {
                item.target.id
                for item in node.body
                if isinstance(item, ast.AnnAssign) and isinstance(item.target, ast.Name)
            }
            break
    example = json.loads(example_path.read_text(encoding='utf-8-sig'))
    findings = []
    if set(example) != declared:
        missing = sorted(declared - set(example))
        extra = sorted(set(example) - declared)
        findings.append(Finding(
            (PROBES / 'config.example.json').as_posix(),
            'probe.env.schema',
            f'示例配置键与 ProbeEnvironment 不一致：缺少 {missing}，多余 {extra}',
        ))
    return findings


def _check_scenario_registry(root: Path) -> list[Finding]:
    """确保 loot_injection/*.json 与 scenarios.py SCENARIOS 双向一致，杜绝孤儿场景。"""
    loot_dir = root / PROBES / 'loot_injection'
    scenarios_path = loot_dir / 'scenarios.py'
    if not scenarios_path.is_file():
        return []
    tree = ast.parse(scenarios_path.read_text(encoding='utf-8-sig'))
    registered = set()
    for node in tree.body:
        if isinstance(node, ast.Assign):
            for target in node.targets:
                if isinstance(target, ast.Name) and target.id == 'SCENARIOS' and isinstance(node.value, ast.Dict):
                    for key in node.value.keys:
                        if isinstance(key, ast.Constant) and isinstance(key.value, str):
                            registered.add(key.value)
    findings = []
    disk_jsons = {path.name for path in loot_dir.glob('*.json') if path.is_file()}
    expected_jsons = {f'{name}.json' for name in registered}
    for orphan in sorted(disk_jsons - expected_jsons - NON_SCENARIO_JSON_ALLOWLIST):
        findings.append(Finding(
            (PROBES / 'loot_injection' / orphan).as_posix(),
            'probe.scenario.registry',
            f'未在 scenarios.py SCENARIOS 登记的孤儿 JSON 文件：{orphan}',
        ))
    for missing in sorted(expected_jsons - disk_jsons):
        findings.append(Finding(
            (PROBES / 'loot_injection/scenarios.py').as_posix(),
            'probe.scenario.registry',
            f'SCENARIOS 登记了不存在的期望文件：{missing}',
        ))
    return findings


def _check_datapack_modifiers(root: Path) -> list[Finding]:
    """确保 tools/probes/datapack 下的 GLM 文件全部在 global_loot_modifiers.json 挂接。"""
    datapack = root / PROBES / 'datapack/data'
    glm_index = datapack / 'neoforge/loot_modifiers/global_loot_modifiers.json'
    mod_dir = datapack / 'usb_probe/loot_modifiers'
    if not glm_index.is_file() or not mod_dir.is_dir():
        return []
    entries = set(json.loads(glm_index.read_text(encoding='utf-8-sig')).get('entries', ()))
    disk_entries = {f'usb_probe:{path.stem}' for path in mod_dir.glob('*.json') if path.is_file()}
    findings = []
    for dead in sorted(disk_entries - entries):
        findings.append(Finding(
            (PROBES / 'datapack/data/usb_probe/loot_modifiers' / f'{dead.split(":", 1)[1]}.json').as_posix(),
            'probe.datapack.glm',
            f'未在 global_loot_modifiers.json 挂接的死修改器文件：{dead}',
        ))
    for missing in sorted(entries - disk_entries):
        if missing.startswith('usb_probe:'):
            findings.append(Finding(
                (PROBES / 'datapack/data/neoforge/loot_modifiers/global_loot_modifiers.json').as_posix(),
                'probe.datapack.glm',
                f'global_loot_modifiers.json 引用了缺失的修改器文件：{missing}',
            ))
    return findings


def _check_catalog(root: Path) -> list[Finding]:
    """由探针目录自身的校验入口检查定义、夹具组、套件与脚本模块引用。"""
    probes_root = str(root / 'tools' / 'probes')
    if probes_root not in sys.path:
        sys.path.insert(0, probes_root)
    try:
        from probelib.selection import validate_catalog
        validate_catalog()
    except Exception as error:
        return [Finding('tools/probes/probelib/selection.py', 'probe.catalog', f'探针目录校验失败: {error}')]
    return []


def _bridge_manifest(root: Path, sources_by_path: dict) -> dict:
    manifest = {}
    for path, source in sources_by_path.items():
        if not Path(path).relative_to(root).is_relative_to(BRIDGE_JAVA):
            continue
        for _, _, owner in source.types:
            if not owner.startswith('com.meteorite.tools.probe.'):
                continue
            entry = manifest.setdefault(owner, {'methods': defaultdict(set), 'fields': set()})
            for kind, name, args, _ in members(source, owner):
                if kind in ('static', 'method'):
                    entry['methods'][name].add(len(args))
                elif kind == 'field':
                    entry['fields'].add(name)
    return manifest


def _count_arguments(content: str, open_index: int, masked: str) -> int:
    depth = 1
    count = 0
    has_token = False
    index = open_index + 1
    while index < len(content) and depth > 0:
        char = masked[index]
        if char in '([{':
            depth += 1
            has_token = True
        elif char in ')]}':
            depth -= 1
            if depth == 0:
                break
        elif char == ',' and depth == 1:
            count += 1
        elif not char.isspace():
            has_token = True
        index += 1
    return count + 1 if has_token else 0


def _check_bridge_operations(root: Path, sources_by_path: dict) -> list[Finding]:
    manifest = _bridge_manifest(root, sources_by_path)
    files = repository_files(root)
    findings = []
    if not manifest:
        return [Finding('tools/checks/checkslib/probe_contracts.py', 'probe.bridge.manifest', '无法从桥接源码解析导出操作清单')]
    wrappers = defaultdict(set)
    wrapper_re = re.compile(
        r'''Probe\.([A-Za-z_$][\w$]*)\s*=\s*function\s*\(\s*\)\s*\{\s*return\s+this\.type\(\s*['"](com\.meteorite\.tools\.probe\.[\w.$]+)['"]\s*\)\s*;\s*\}\s*;'''
    )
    js_files = [path for path in files if path.suffix == '.js' and path.relative_to(root).is_relative_to(PROBES)]
    for path in js_files:
        content = path.read_text(encoding='utf-8-sig')
        commentless = _mask_js_comments(content)
        spans = _js_string_spans(content)
        for match in wrapper_re.finditer(commentless):
            if not _inside_js_string(match.start(), spans):
                wrappers[match[1]].add(match[2].replace('$', '.'))

    direct_re = re.compile(r'''(?:this|Probe)\s*\.\s*type\(\s*['"](com\.meteorite\.tools\.probe\.[\w.$]+)['"]\s*\)\s*\.\s*([A-Za-z_$][\w$]*)\s*(\()''')
    wrapper_call_re = re.compile(r'''(?:this|Probe)\s*\.\s*([A-Za-z_$][\w$]*)\s*\(\s*\)\s*\.\s*([A-Za-z_$][\w$]*)\s*(\()''')
    alias_def_re = re.compile(r'''(?:var|let|const)\s+([A-Za-z_$][\w$]*)\s*=\s*(?:this|Probe)\.([A-Za-z_$][\w$]*)\s*\(\s*\)(?!\s*\.)''')
    alias_type_re = re.compile(r'''(?:var|let|const)\s+([A-Za-z_$][\w$]*)\s*=\s*(?:this|Probe)\.type\(\s*['"](com\.meteorite\.tools\.probe\.[\w.$]+)['"]\s*\)(?!\s*\.)''')
    call_re = re.compile(r'''\b([A-Za-z_$][\w$]*)\s*\.\s*([A-Za-z_$][\w$]*)\s*(\()''')

    for path in js_files:
        relative = path.relative_to(root).as_posix()
        content = path.read_text(encoding='utf-8-sig')
        commentless = _mask_js_comments(content)
        masked = _blank_js_literals(content)
        spans = _js_string_spans(content)
        local_alias = {}
        for match in alias_def_re.finditer(masked):
            targets = wrappers.get(match[2], set())
            if targets:
                local_alias.setdefault(match[1], set()).update(targets)
        for match in alias_type_re.finditer(commentless):
            if not _inside_js_string(match.start(), spans):
                local_alias.setdefault(match[1], set()).add(match[2].replace('$', '.'))
        checked = set()

        def validate(classes: set[str], method: str, open_index: int, location: int):
            args = _count_arguments(content, open_index, masked)
            key = (frozenset(classes), method, args, location)
            if key in checked:
                return
            checked.add(key)
            if not any(method in manifest.get(owner, {}).get('methods', {}) and
                       args in manifest[owner]['methods'][method] for owner in classes):
                findings.append(Finding(relative, 'probe.bridge.operation',
                                        f'桥接操作不存在或参数数量不符: {",".join(sorted(classes))}.{method}/{args}', location))

        for match in wrapper_call_re.finditer(masked):
            targets = wrappers.get(match[1])
            if targets:
                validate(targets, match[2], match.start(3), content.count('\n', 0, match.start()) + 1)
        for match in direct_re.finditer(commentless):
            if not _inside_js_string(match.start(), spans):
                validate({match[1].replace('$', '.')}, match[2], match.start(3), content.count('\n', 0, match.start()) + 1)
        for alias, targets in local_alias.items():
            for match in call_re.finditer(masked):
                if match[1] == alias:
                    validate(targets, match[2], match.start(3), content.count('\n', 0, match.start()) + 1)
    return findings


def _blank_js_literals(content: str) -> str:
    return JS_PARTS.sub(lambda match: ' ' * len(match[0]), content)


def _js_exports(path: Path) -> set[str]:
    content = path.read_text(encoding='utf-8-sig')
    stripped = _blank_js_literals(content)
    exports = set(re.findall(r'\bProbe\.([A-Za-z_$][\w$]*)\s*=', stripped))
    if path.name == 'shared.js':
        exports.update(re.findall(r'^    ([A-Za-z_$][\w$]*):', stripped, re.MULTILINE))
    return exports


def _script_scopes(root: Path):
    probes_root = str(root / 'tools' / 'probes')
    tools_root = str(root / 'tools')
    for path in (tools_root, probes_root):
        if path not in sys.path:
            sys.path.insert(0, path)
    from probelib import benchmarks, inspect_tooltips, selection
    from loot_injection import hosts, observation, observation_mods, relics_unified, scenarios

    scopes = []
    seen = set()

    def add(label, sides, modules, recipe_cards=False):
        sides = tuple(dict.fromkeys(sides))
        key = (sides, tuple(modules), bool(recipe_cards))
        if key not in seen:
            seen.add(key)
            scopes.append((label, sides, tuple(modules), bool(recipe_cards)))

    for name in selection.CASES:
        for plan in selection.sessions([name]):
            add(f'case:{name}', plan.needs.sides, plan.modules, plan.needs.recipe_cards)
    for suite, names in selection.SUITES.items():
        if not names:
            continue
        for plan in selection.sessions(names):
            add(f'suite:{suite}', plan.needs.sides, plan.modules, plan.needs.recipe_cards)
    for name, spec in benchmarks.BENCHMARKS.items():
        add(f'benchmark:{name}', spec.needs.sides, spec.modules, spec.needs.recipe_cards)
    add('inspect-tooltips', ('server', 'client'), inspect_tooltips.SCRIPT_MODULES)
    loot_dir = root / 'tools/probes/loot_injection'
    for name in scenarios.SCENARIOS:
        path = loot_dir / f'{name}.json'
        if not path.is_file():
            continue
        expected = json.loads(path.read_text(encoding='utf-8-sig'))
        frequency = expected.pop('frequency', {})
        gui = 'client' in expected or expected.get('blackboxFixture') or 'linkedModUi' in expected or 'phases' in expected
        modules = scenarios.script_modules(expected, gui=gui, frequency=frequency)
        add(f'loot:{name}', ('server', 'client') if gui else ('server',), modules)
    for module in (hosts, observation, observation_mods, relics_unified):
        add(f'loot:{module.__name__.rsplit(".", 1)[-1]}', ('server', 'client'), module.SCRIPT_MODULES)
    return scopes


def _base_script_files(side: str, recipe_cards: bool) -> tuple[str, ...]:
    files = ['scripts/shared.js', f'scripts/{side}.js']
    if side == 'client':
        files.append('scripts/ui.js')
        if recipe_cards:
            files.append('scripts/recipe_cards.js')
    return tuple(files)


def _check_script_surface(root: Path) -> list[Finding]:
    """按真实会话的端与模块集合校验导入、重复导出和静态可判定的 Probe 引用。"""
    probes_dir = root / 'tools/probes'
    try:
        scopes = _script_scopes(root)
    except Exception as error:
        return [Finding('tools/probes/probelib/selection.py', 'probe.js.catalog', f'无法读取探针脚本声明: {error}')]
    findings = []
    all_exports = set()
    base_paths = {
        path for side in ('server', 'client') for recipe_cards in (False, True)
        for path in _base_script_files(side, recipe_cards)
    }
    declared_paths = set()
    seen_missing = set()
    seen_side = set()
    seen_duplicates = set()
    seen_references = set()
    for label, sides, modules, recipe_cards in scopes:
        for module in modules:
            declared_paths.add(module.path)
            path = probes_dir / module.path
            if not path.is_file() and module.path not in seen_missing:
                seen_missing.add(module.path)
                findings.append(Finding(
                    'tools/probes/probelib/definition.py', 'probe.js.module',
                    f'{label} 声明了不存在的脚本模块: {module.path}',
                ))
            if module.side != 'both' and module.side not in sides and (module.path, module.side) not in seen_side:
                seen_side.add((module.path, module.side))
                findings.append(Finding(
                    'tools/probes/probelib/definition.py', 'probe.js.module',
                    f'{label} 声明了 {module.side} 端模块 {module.path}，但该会话不启动该端',
                ))
        allowed_by_side = {}
        for side in sides:
            declared = list(dict.fromkeys(
                module.path for module in modules if module.side in (side, 'both')
            ))
            files = list(dict.fromkeys((*_base_script_files(side, recipe_cards), *declared)))
            owners = {}
            for relative in files:
                path = probes_dir / relative
                if not path.is_file():
                    continue
                for name in _js_exports(path):
                    owners.setdefault(name, []).append(relative)
            allowed_by_side[side] = set(owners)
            all_exports.update(owners)
            for name, paths in sorted(owners.items()):
                if len(paths) < 2:
                    continue
                key = (side, name, tuple(paths))
                if key in seen_duplicates:
                    continue
                seen_duplicates.add(key)
                locations = ', '.join((probes_dir / path).relative_to(root).as_posix() for path in paths)
                findings.append(Finding(
                    'tools/probes/scripts', 'probe.js.export',
                    f'{label} 的 {side} 端重复导出 Probe.{name}: {locations}',
                ))
        loaded_sides = {}
        for module in modules:
            for side in sides:
                if module.side in (side, 'both'):
                    loaded_sides.setdefault(module.path, set()).add(side)
        for module_path, module_sides in loaded_sides.items():
            path = probes_dir / module_path
            if not path.is_file():
                continue
            allowed = set().union(*(allowed_by_side[side] for side in module_sides))
            stripped = _blank_js_literals(path.read_text(encoding='utf-8-sig'))
            references = list(re.finditer(r'\bProbe\.([A-Za-z_$][\w$]*)\b(?!\s*=(?!=))', stripped))
            side_label = '/'.join(sorted(module_sides))
            for match in references:
                name = match.group(1)
                key = (module_path, tuple(sorted(module_sides)), name)
                if name in allowed or key in seen_references:
                    continue
                seen_references.add(key)
                line = stripped.count('\n', 0, match.start()) + 1
                findings.append(Finding(
                    path.relative_to(root).as_posix(), 'probe.js.reference',
                    f'{label} 的 {side_label} 端引用了未导出的 Probe.{name}',
                    line,
                ))
    for path in sorted(probes_dir.rglob('*.js')):
        relative = path.relative_to(probes_dir).as_posix()
        if relative not in declared_paths and relative not in base_paths:
            findings.append(Finding(
                path.relative_to(root).as_posix(), 'probe.js.module',
                f'脚本未在任何探针、基准或专项会话中声明: {relative}',
            ))
    for path in sorted(probes_dir.rglob('*.py')):
        try:
            tree = ast.parse(path.read_text(encoding='utf-8-sig'))
        except SyntaxError:
            continue
        relative = path.relative_to(root).as_posix()
        for node in ast.walk(tree):
            if not (isinstance(node, ast.Constant) and isinstance(node.value, str)):
                continue
            for match in re.finditer(r'\bProbe\.([A-Za-z_$][\w$]*)\s*\(', node.value):
                name = match.group(1)
                if name not in all_exports:
                    line = node.lineno + node.value.count('\n', 0, match.start())
                    findings.append(Finding(relative, 'probe.js.reference', f'引用了未导出的 Probe.{name}', line))
    return findings
