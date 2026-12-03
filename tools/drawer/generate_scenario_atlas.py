"""生成场景页专用底板图集 (textures/gui/scenario_panels.png, 128x16 RGBA)。"""
from __future__ import annotations

from drawlib import AtlasBuilder, RenderResult, TextureSpec, run_texture_cli

WIDTH = 128
HEIGHT = 16


def _panel(fill: tuple[int, int, int, int], border: tuple[int, int, int, int],
           highlight: tuple[int, int, int, int], shadow: tuple[int, int, int, int]):
    def paint(canvas):
        canvas.bevel_rect(0, 0, 16, 16, border=border, fill=fill,
                          top_left=highlight, bottom=shadow, right=shadow)
    return paint


def _rounded_card(fill: str, border: str, highlight: str, shadow: str):
    """绘制不透明预烘焙的圆角羊皮纸卡片（仅外四角保留 alpha=0，兼容非混合 blit）。"""
    def paint(canvas):
        canvas.rounded_rect(0, 0, 16, 16, radius=3, fill=fill, border=border)
        canvas.hline(3, 1, 10, highlight)
        canvas.vline(1, 3, 10, highlight)
        canvas.hline(3, 14, 10, shadow)
        canvas.vline(14, 3, 10, shadow)
    return paint


def render() -> RenderResult:
    """集中存放场景页、浮层、详情卡片与书本合集卡片的 9-slice 底板。"""
    atlas = AtlasBuilder(WIDTH, HEIGHT)
    atlas.paint('SCENARIO_PANEL', 0, 0, 16, 16,
                _panel((242, 229, 198, 255), (180, 155, 115, 255),
                       (255, 244, 217, 255), (223, 204, 164, 255)))
    atlas.paint('SCENARIO_SECTION', 16, 0, 16, 16,
                _rounded_card('#F5ECDA', '#BCA068', '#FFFDF7', '#E2D1AB'))
    atlas.paint('SCENARIO_CARD', 32, 0, 16, 16,
                _rounded_card('#FAF4E6', '#C6AE80', '#FFFDF8', '#E7D8B8'))
    atlas.paint('SCENARIO_CARD_HOVER', 48, 0, 16, 16,
                _rounded_card('#FFF9EC', '#C59238', '#FFFFFF', '#EED8A2'))
    atlas.paint('SCENARIO_SELECTED', 64, 0, 16, 16,
                _rounded_card('#F6E2B8', '#B37626', '#FFF4D4', '#E3C386'))
    atlas.paint('SCENARIO_CARD_HERO', 80, 0, 16, 16,
                _rounded_card('#F6ECD5', '#B38A48', '#FFFBF0', '#DFC99B'))
    atlas.paint('SCENARIO_COLLECTION', 96, 0, 16, 16,
                _rounded_card('#F0E3C4', '#BC9D68', '#FFF8E8', '#DCC99E'))
    atlas.paint('SCENARIO_COLLECTION_HOVER', 112, 0, 16, 16,
                _rounded_card('#FCF3DC', '#C89030', '#FFFFFF', '#EDD296'))
    return atlas.build()


SPEC = TextureSpec(
    name='scenario_atlas',
    description=__doc__ or '生成场景页专用底板图集',
    relative_output='common/src/main/resources/assets/unsuspiciousblock/textures/gui/scenario_panels.png',
    render=render,
)


if __name__ == '__main__':
    raise SystemExit(run_texture_cli(SPEC))
