"""按文件约定发现用例并按启动材料组织会话。"""
from dataclasses import dataclass, replace
from importlib import import_module
from inspect import signature
from pathlib import Path

from .autojs import ProbeError
from .definition import PROBE_ID, PROBES_ROOT, LaunchNeeds, ProbeSpec
from .fixtures import DATAPACK_ROOT


SUITE_NAMES = ('core', 'journal-catalog', 'journal-ui')
CASE_DIR = Path(__file__).resolve().parent


@dataclass(frozen=True, slots=True)
class SessionPlan:
    needs: LaunchNeeds
    cases: tuple[str, ...]

    def describe(self):
        return dict(selected=self.cases, **self.needs.describe())


def _validate(spec: ProbeSpec):
    context = f'{spec.location} [{spec.id}]'
    if not PROBE_ID.fullmatch(spec.id) or not spec.purpose.strip():
        raise ProbeError(f'{context} 需要短横线分隔的小写 ID 和用例用途')
    if len(signature(spec.execute).parameters) != 1:
        raise ProbeError(f'{context} 用例函数应接收一个 Case 参数')
    if spec.surface not in ('server', 'gui'):
        raise ProbeError(f'{context} 未知观察面 {spec.surface}')
    if spec.surface == 'gui' and 'client' not in spec.needs.sides:
        raise ProbeError(f'{context} GUI 用例需要客户端')
    if spec.asset and spec.surface != 'gui':
        raise ProbeError(f'{context} 素材用例需要 GUI 观察面')
    if unknown := set(spec.suites) - set(SUITE_NAMES):
        raise ProbeError(f'{context} 未知套件 {sorted(unknown)}')
    ids = [check.id for check in spec.required]
    if not ids or len(set(ids)) != len(ids):
        raise ProbeError(f'{context} 必验项需要非空且 ID 唯一，当前为 {ids}')
    for module in spec.needs.modules:
        if not (PROBES_ROOT / module.path).is_file():
            raise ProbeError(f'{context} 缺少脚本 {module.path}')
    for relative in spec.needs.fixtures:
        if not (DATAPACK_ROOT / relative).is_file():
            raise ProbeError(f'{context} 缺少夹具 {relative}')


def discover() -> dict[str, ProbeSpec]:
    definitions = {}
    for path in sorted(CASE_DIR.glob('*_cases.py')):
        try:
            module = import_module(f'.{path.stem}', __package__)
        except (ImportError, NameError, SyntaxError, TypeError, ValueError, ProbeError) as error:
            raise ProbeError(f'{path.name} 声明加载失败，{error}') from error
        local = [spec for spec in vars(module).values()
                 if isinstance(spec, ProbeSpec) and spec.execute.__module__ == module.__name__]
        if not local:
            raise ProbeError(f'{path.name} 缺少 @probe 用例，请将共享函数放入场景模块')
        for spec in local:
            _validate(spec)
            if spec.id in definitions:
                previous = definitions[spec.id]
                raise ProbeError(f'探针 ID {spec.id} 重复，见 {previous.location} 和 {spec.location}')
            definitions[spec.id] = spec

    # 显式顺序用于固定套件的执行次序，普通新增用例按 ID 排列。
    ordered = sorted(definitions.values(), key=lambda spec: (spec.order is None, spec.order, spec.id))
    return {spec.id: spec for spec in ordered}


CASES = discover()


def _build_suites() -> dict[str, tuple[str, ...]]:
    suites = {
        suite: tuple(name for name, spec in CASES.items() if suite in spec.suites)
        for suite in SUITE_NAMES
    }
    suites['all'] = tuple(name for name, spec in CASES.items() if not spec.asset)
    suites['assets'] = tuple(name for name, spec in CASES.items() if spec.asset)
    return suites


SUITES = _build_suites()


def sessions(selected, languages=('en_us',)):
    """同一启动条件的用例共享会话，独立世界和素材按用例隔离。"""
    groups = {}
    for name in selected:
        spec = CASES[name]
        isolated = spec.needs.own_world or spec.asset
        key = name if isolated else spec.needs.session_key()
        groups.setdefault(key, []).append(name)

    plans = []
    for names in groups.values():
        first = CASES[names[0]]
        modules = dict.fromkeys(module for name in names for module in CASES[name].needs.modules)
        fixtures = dict.fromkeys(path for name in names for path in CASES[name].needs.fixtures)
        needs = replace(first.needs, modules=tuple(modules), fixtures=tuple(fixtures))
        if first.asset:
            plans.extend(SessionPlan(replace(needs, language=language), tuple(names)) for language in languages)
        else:
            plans.append(SessionPlan(needs, tuple(names)))
    return plans


def describe_case(name):
    spec = CASES[name]
    return dict(id=name, location=spec.location, purpose=spec.purpose, surface=spec.surface,
                asset=spec.asset,
                suites=[suite for suite, members in SUITES.items() if name in members],
                checks=[dict(id=check.id, basis=check.basis, source=check.source) for check in spec.required],
                **spec.needs.describe())


def script_scopes():
    """枚举每种可安装的脚本集合，包括单例、套件和专项。"""
    from loot_injection import observation
    from loot_injection.run import parse
    from loot_injection.scenarios import planned_scenarios
    from . import benchmarks, inspect_tooltips

    for name, spec in CASES.items():
        yield f'case:{name}', spec.needs
    for suite, names in SUITES.items():
        for plan in sessions(names):
            yield f'suite:{suite}', plan.needs
    for name, benchmark in benchmarks.BENCHMARKS.items():
        yield f'benchmark:{name}', benchmark.needs
    yield 'inspect-tooltips', inspect_tooltips.NEEDS
    yield 'loot:observation', observation.NEEDS
    for scenario in planned_scenarios(parse(['--plan'])):
        yield f"loot:{scenario.plan['id']}", scenario.needs
