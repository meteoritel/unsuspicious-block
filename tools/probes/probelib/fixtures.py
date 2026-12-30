"""探针夹具组：具名声明、存在性校验与解析为既有相对路径元组。"""
from dataclasses import dataclass
from pathlib import Path

from .autojs import ProbeError
from .execution import write_json


DATAPACK_ROOT = Path(__file__).resolve().parents[1] / 'datapack'
PACK = 'pack.mcmeta'
FILE_SCAN = 'data/usb_probe/loot_table/archaeology/scan.json'
FILE_SCAN_ENTRY = 'data/usb_probe/unsuspiciousblock/loot_invocation_entries/scan.json'
FILE_LUCK_SIM = 'data/usb_probe/loot_table/archaeology/luck_sim.json'
FILE_LUCK_SIM_ENTRY = 'data/usb_probe/unsuspiciousblock/loot_invocation_entries/luck_sim.json'
FILE_UI_EVOLUTION = 'data/usb_probe/loot_table/archaeology/ui_evolution.json'
FILE_UI_EVOLUTION_ENTRY = 'data/usb_probe/unsuspiciousblock/loot_invocation_entries/ui_evolution.json'
FILE_COMPLETE = 'data/usb_probe/loot_table/archaeology/complete.json'
FILE_RIVER = 'data/unsuspiciousblock/loot_table/gameplay/panning/river.json'
FILE_TRADES = 'data/usb_probe/merchant_cat_trades/architecture.json'


@dataclass(frozen=True)
class FixtureBundle:
    """一组随探针一起加载的夹具文件。"""

    name: str
    files: tuple[str, ...]

    def resolve(self) -> tuple[str, ...]:
        for relative in self.files:
            if not (DATAPACK_ROOT / relative).is_file():
                raise ProbeError(f'夹具组 {self.name} 缺少文件: {relative}')
        return self.files


def fixture_files(*parts, extra: tuple[str, ...] = ()) -> tuple[str, ...]:
    """按声明顺序合并夹具组或路径，校验存在并去重。"""
    resolved: list[str] = []
    for part in parts:
        if isinstance(part, FixtureBundle):
            resolved.extend(part.resolve())
        elif isinstance(part, str):
            resolved.append(part)
        else:
            resolved.extend(part)
    resolved.extend(extra)
    for relative in resolved:
        if not (DATAPACK_ROOT / relative).is_file():
            raise ProbeError(f'夹具文件不存在: {relative}')
    return tuple(dict.fromkeys(resolved))


ARENA = FixtureBundle('arena', (
    'data/usb_probe/function/arena/base.mcfunction',
    'data/usb_probe/function/arena/clear.mcfunction',
))
JOURNAL_SCAN = FixtureBundle('journal-scan', fixture_files(
    ARENA,
    'data/usb_probe/function/arena/scan.mcfunction',
    FILE_SCAN, FILE_SCAN_ENTRY,
))
JOURNAL_CATALOG = FixtureBundle('journal-catalog', fixture_files(
    JOURNAL_SCAN,
    'data/usb_probe/loot_table/archaeology/loading_parent.json',
    'data/usb_probe/loot_table/loading_child.json',
))
JOURNAL_RESTART = FixtureBundle('journal-restart', fixture_files(
    ARENA,
    'data/usb_probe/function/arena/scan.mcfunction',
    FILE_COMPLETE,
))
SIMULATION_RELOAD = FixtureBundle('simulation-reload', fixture_files(
    JOURNAL_SCAN, FILE_LUCK_SIM, FILE_LUCK_SIM_ENTRY,
))
UI_EVOLUTION = FixtureBundle('ui-evolution', fixture_files(
    JOURNAL_SCAN, FILE_UI_EVOLUTION, FILE_UI_EVOLUTION_ENTRY,
))
PANNING_SETTLEMENT = FixtureBundle('panning-settlement', fixture_files(
    ARENA, FILE_RIVER,
    'data/usb_probe/function/arena/panning.mcfunction',
))
PANNING_GENERATION = FixtureBundle('panning-generation', (
    'data/usb_probe/function/arena/panning_generation.mcfunction',
))
CORE_INVENTORY = FixtureBundle('core-inventory', ARENA.files)
CORE_CATALOG = FixtureBundle('core-catalog', (PACK,))
MERCHANT = FixtureBundle('merchant', (FILE_TRADES,))
CAT_BOND = FixtureBundle('cat-bond', ('data/usb_probe/function/cat_bond_command.mcfunction',))
WIKI_WORKSHOP = FixtureBundle('wiki-workshop', ('data/usb_probe/function/wiki/workshop.mcfunction',))
WIKI_SCAN = FixtureBundle('wiki-scan', (
    'data/usb_probe/function/wiki/scan.mcfunction',
    *(f'data/usb_probe/loot_table/wiki/{name}.json'
      for name in ('ancient_coin', 'ancient_coin_2', 'ancient_coin_3', 'archer', 'diamond', 'emerald', 'prize')),
))
WIKI_JOURNAL = FixtureBundle('wiki-journal', fixture_files(
    WIKI_WORKSHOP,
    'data/usb_probe/function/wiki/journal.mcfunction',
))
LOOT_UI = FixtureBundle('loot-ui', (
    *ARENA.files,
    'data/usb_probe/function/arena/loot_ui_matrix.mcfunction',
    'data/usb_probe/loot_table/archaeology/natural_parent.json',
    'data/usb_probe/unsuspiciousblock/loot_invocation_entries/natural_parent.json',
    'data/usb_probe/tags/item/debug_matrix_gems.json',
    'data/usb_probe/loot_table/debug/matrix_child.json',
    'data/usb_probe/loot_table/debug/glm_bonus.json',
    'data/usb_probe/loot_table/archaeology/debug/matrix_cycle_a.json',
    'data/usb_probe/loot_table/archaeology/debug/matrix_cycle_b.json',
    'data/usb_probe/loot_table/archaeology/debug/ui_matrix.json',
    'data/usb_probe/loot_table/archaeology/debug/ui_glm_matrix.json',
    'data/usb_probe/loot_table/archaeology/debug/ui_glm_sampled.json',
    'data/usb_probe/loot_table/archaeology/debug/ui_glm_world.json',
    'data/usb_probe/loot_table/archaeology/debug/ui_tool_matrix.json',
    'data/neoforge/loot_modifiers/global_loot_modifiers.json',
    'data/usb_probe/loot_modifiers/debug_ui_direct.json',
    'data/usb_probe/loot_modifiers/debug_ui_filter.json',
    'data/usb_probe/loot_modifiers/debug_ui_piece.json',
    'data/usb_probe/loot_modifiers/debug_ui_unknown_append.json',
    'data/usb_probe/loot_modifiers/debug_ui_world_replace.json',
    'data/usb_probe/unsuspiciousblock/loot_invocation_entries/debug_ui_matrix.json',
    'data/usb_probe/unsuspiciousblock/loot_invocation_entries/debug_ui_glm_matrix.json',
    'data/usb_probe/unsuspiciousblock/loot_invocation_entries/debug_ui_glm_sampled.json',
    'data/usb_probe/unsuspiciousblock/loot_invocation_entries/debug_ui_glm_world.json',
    'data/usb_probe/unsuspiciousblock/loot_invocation_entries/debug_ui_tool_matrix.json',
    'data/usb_probe/unsuspiciousblock/loot_invocation_entries/debug_matrix_cycle_a.json',
))


def write_graph_fixtures(pack):
    def graph(path, entries):
        write_json(pack / ('loot_table/architecture_graph/' + path + '.json'),
                   {'type': 'minecraft:generic', 'pools': [{'rolls': 1, 'entries': entries}]})

    def reference(path, **fields):
        return {'type': 'minecraft:loot_table', 'value': 'usb_probe:architecture_graph/' + path, **fields}

    graph('leaf', [{'type': 'minecraft:item', 'name': 'minecraft:stone'}])
    for layer in range(1, 13):
        below = [reference(f'{layer-1}_{side}') for side in ('a', 'b')] if layer > 1 else [reference('leaf')]
        for side in ('a', 'b'):
            graph(f'{layer}_{side}', below)
    graph('different', [
        reference('leaf', conditions=[{'condition': 'minecraft:random_chance', 'chance': 0.5}]),
        reference('leaf', functions=[{'function': 'minecraft:set_count', 'count': 2}]),
    ])
    graph('different_root', [reference('different')])
    for entry in ('leaf', '4_a', '9_a', '12_a', 'different_root'):
        write_json(pack / f'unsuspiciousblock/loot_invocation_entries/arch_graph_{entry}.json',
                   {'schema_version': 1, 'table': f'usb_probe:architecture_graph/{entry}', 'host': 'minecraft:chest'})
