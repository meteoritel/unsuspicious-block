"""探针声明与分端脚本计划。"""
from collections.abc import Callable
from dataclasses import dataclass, field, replace
from pathlib import Path
import re
from typing import TYPE_CHECKING

from .autojs import ProbeError
from .verdicts import Check

if TYPE_CHECKING:
    from .cases import Case


PROBES_ROOT = Path(__file__).resolve().parents[1]
WITH_CLIENT = ('server', 'client')
PROBE_ID = re.compile(r'[a-z][a-z0-9]*(?:-[a-z0-9]+)*')


@dataclass(frozen=True, slots=True)
class ScriptModule:
    """声明脚本路径与安装端，both 表示所有启用 AutoJS 的端。"""

    side: str
    path: str

    def __post_init__(self):
        if self.side not in (*WITH_CLIENT, 'both'):
            raise ProbeError(f'未知脚本端 {self.side}')
        path = Path(self.path)
        if path.is_absolute() or '..' in path.parts or path.suffix != '.js' or path.as_posix() != self.path:
            raise ProbeError(f'脚本应使用探针目录下的相对 JS 路径 {self.path}')


@dataclass(frozen=True, slots=True)
class LaunchNeeds:
    sides: tuple[str, ...] = ('server',)
    fixtures: tuple[str, ...] = ()
    recipe_cards: bool = False
    own_world: bool = False
    autojs: tuple[str, ...] | None = None
    language: str = 'en_us'
    loot_debug: bool = False
    loot_fixture: bool = False
    loot_fixture_datapack_glms: bool = False
    wiki_desert: bool = False
    normal_world: bool = False
    tracked_tables: tuple[str, ...] = ()
    loot_profile: bool = False
    own_world_reason: str = field(default='', compare=False)
    modules: tuple[ScriptModule, ...] = ()

    def __post_init__(self):
        if self.sides not in (('server',), WITH_CLIENT):
            raise ProbeError(f'无效的启动端 {self.sides}')
        if not set(self.script_sides).issubset(self.sides):
            raise ProbeError(f'AutoJS 端 {self.script_sides} 超出启动端 {self.sides}')
        if self.own_world and not self.own_world_reason.strip():
            raise ProbeError('独立世界需要声明 own_world_reason')
        if self.recipe_cards and 'client' not in self.script_sides:
            raise ProbeError('配方卡片需要客户端 AutoJS')
        for module in self.modules:
            if not self.script_sides or module.side not in (*self.script_sides, 'both'):
                raise ProbeError(f'{module.path} 需要 {module.side} 端 AutoJS，当前启用 {self.script_sides}')

    @property
    def script_sides(self):
        return self.sides if self.autojs is None else self.autojs

    @property
    def scripts(self) -> dict[str, tuple[str, ...]]:
        """生成运行、预览和静态门禁共用的有序安装清单。"""
        files = {}
        for side in self.script_sides:
            paths = ['scripts/shared.js', f'scripts/{side}.js']
            if side == 'client':
                paths.append('scripts/ui.js')
                if self.recipe_cards:
                    paths.append('scripts/recipe_cards.js')
            paths.extend(module.path for module in self.modules if module.side in (side, 'both'))
            files[side] = tuple(dict.fromkeys(paths))
        return files

    def session_key(self):
        """共享会话合并脚本，保留其余启动材料的隔离语义。"""
        return replace(self, modules=())

    def describe(self):
        return dict(sides=self.sides, autojs=self.script_sides, fixtures=self.fixtures,
                    recipeCards=self.recipe_cards, ownWorld=self.own_world,
                    ownWorldReason=self.own_world_reason, language=self.language,
                    lootDebug=self.loot_debug, lootFixture=self.loot_fixture, wikiDesert=self.wiki_desert,
                    lootFixtureDatapackGlms=self.loot_fixture_datapack_glms,
                    normalWorld=self.normal_world, trackedTables=self.tracked_tables,
                    lootProfile=self.loot_profile, scripts=self.scripts)


SERVER = LaunchNeeds()
CLIENT_SERVER = LaunchNeeds(WITH_CLIENT)


@dataclass(frozen=True, slots=True)
class ProbeSpec:
    id: str
    execute: Callable[['Case'], None]
    purpose: str
    required: tuple[Check, ...]
    needs: LaunchNeeds
    surface: str
    suites: tuple[str, ...]
    manual: bool
    asset: bool
    order: int | None

    @property
    def source(self):
        return Path(self.execute.__code__.co_filename)

    @property
    def location(self):
        return f'{self.source.relative_to(PROBES_ROOT).as_posix()}:{self.execute.__code__.co_firstlineno}'


def probe(id: str, *, purpose: str, required: tuple[Check, ...], needs: LaunchNeeds = SERVER,
          surface: str = 'server', suites: tuple[str, ...] = (), manual: bool = False,
          asset: bool = False, order: int | None = None):
    """将执行函数与声明绑定为用例，发现模块时统一收集。"""
    def declare(execute):
        return ProbeSpec(id, execute, purpose, required, needs, surface, suites, manual, asset, order)

    return declare
