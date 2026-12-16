"""按用例模块聚合探针定义，校验目录并按启动需求组织隔离会话。"""
from dataclasses import dataclass, replace
from pathlib import Path

from . import cases, command_cases, journal_cases, loot_ui_cases, recipe_cards, wiki_journal, wiki_scenes, world_cases
from .autojs import ProbeError
from .definition import ProbeSpec, ScriptModule
from .fixtures import DATAPACK_ROOT
from .runtime import LaunchNeeds


SUITE_NAMES = ('core', 'journal-catalog', 'journal-ui')
PROBES_ROOT = Path(__file__).resolve().parents[1]
MODULES = (cases, journal_cases, world_cases, loot_ui_cases, recipe_cards, command_cases, wiki_scenes, wiki_journal)


@dataclass(frozen=True)
class SessionPlan:
    """一次会话的启动需求、按顺序执行的用例与会话级脚本模块并集。"""

    needs: LaunchNeeds
    cases: tuple[str, ...]
    modules: tuple[ScriptModule, ...] = ()


def _aggregate() -> dict[str, ProbeSpec]:
    definitions: dict[str, ProbeSpec] = {}
    for module in MODULES:
        for probe_id, spec in module.PROBES.items():
            if probe_id in definitions:
                raise ProbeError(f'探针 ID 重复: {probe_id}')
            if not spec.required:
                raise ProbeError(f'探针 {probe_id} 未声明必验 Check')
            check_ids = [check.id for check in spec.required]
            if len(check_ids) != len(set(check_ids)):
                raise ProbeError(f'探针 {probe_id} 的必验 Check ID 重复: {check_ids}')
            unknown = set(spec.suites) - set(SUITE_NAMES)
            if unknown:
                raise ProbeError(f'探针 {probe_id} 声明了未知套件: {sorted(unknown)}')
            definitions[probe_id] = spec
    return definitions


CASES = _aggregate()


def _build_suites() -> dict[str, tuple[str, ...]]:
    suites = {
        suite: tuple(name for name, spec in CASES.items() if suite in spec.suites)
        for suite in SUITE_NAMES
    }
    suites['all'] = tuple(name for name, spec in CASES.items() if not spec.asset and not spec.manual)
    suites['assets'] = tuple(name for name, spec in CASES.items() if spec.asset and not spec.manual)
    return suites


SUITES = _build_suites()


def validate_catalog():
    """校验定义中引用的脚本模块与夹具路径确实存在。"""
    for probe_id, spec in CASES.items():
        for module in spec.modules:
            if not (PROBES_ROOT / module.path).is_file():
                raise ProbeError(f'探针 {probe_id} 声明了不存在的脚本模块: {module.path}')
        for relative in spec.needs.fixtures:
            if not (DATAPACK_ROOT / relative).is_file():
                raise ProbeError(f'探针 {probe_id} 声明了不存在的夹具: {relative}')
        for suite in spec.suites:
            if suite not in SUITE_NAMES:
                raise ProbeError(f'探针 {probe_id} 声明了未知套件: {suite}')


validate_catalog()


def sessions(selected, languages=('en_us',)):
    """按 session_key 聚合非 own_world 的共享用例，消除相邻排列导致的重复 JVM 启动。"""
    grouped = {}
    order = []
    for name in selected:
        spec = CASES[name]
        needs = spec.needs
        key = ('own', name) if needs.own_world or spec.asset else ('shared', needs.session_key())
        if key not in grouped:
            grouped[key] = []
            order.append(key)
        grouped[key].append(name)

    plans = []
    for key in order:
        names = grouped[key]
        first = CASES[names[0]]
        modules = tuple(dict.fromkeys(
            module for name in names for module in CASES[name].modules
        ))
        if first.asset:
            plans.extend(SessionPlan(replace(first.needs, language=language), tuple(names), modules)
                         for language in languages)
        else:
            plans.append(SessionPlan(first.needs, tuple(names), modules))
    return plans


def describe_cases():
    return [
        dict(id=name, purpose=spec.purpose, surface=spec.surface, manual=spec.manual, asset=spec.asset,
             suites=[suite for suite, members in SUITES.items() if name in members],
             checks=[dict(id=check.id, basis=check.basis, source=check.source) for check in spec.required],
             **spec.needs.describe())
        for name, spec in CASES.items()
    ]
