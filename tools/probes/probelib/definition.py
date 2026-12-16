"""探针定义的公共类型：用例、必验项、启动需求、脚本模块与套件归属。"""
from collections.abc import Callable
from dataclasses import dataclass

from .runtime import LaunchNeeds
from .verdicts import Check


SCRIPT_SIDES = ('server', 'client', 'both')


@dataclass(frozen=True)
class ScriptModule:
    """随会话声明的 AutoJS 脚本模块。"""

    side: str
    path: str

    def __post_init__(self):
        if self.side not in SCRIPT_SIDES:
            raise ValueError(f'未知脚本端: {self.side}')


@dataclass(frozen=True)
class ProbeSpec:
    """一个探针的完整声明：实现、启动需求、必验项、脚本模块与套件归属。"""

    execute: Callable[['Case'], None]
    surface: str
    purpose: str
    required: tuple[Check, ...]
    needs: LaunchNeeds = LaunchNeeds()
    modules: tuple[ScriptModule, ...] = ()
    suites: tuple[str, ...] = ()
    manual: bool = False
    asset: bool = False
