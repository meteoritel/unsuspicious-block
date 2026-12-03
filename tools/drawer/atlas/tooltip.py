"""来源：考古笔记暗底古铜墨板 Tooltip 专用高对比 10x10 像素图标 (JournalRichTooltip / JournalTooltipBuilder / ScenarioLabel)。"""
from __future__ import annotations

if __package__ in (None, ''):
    from pathlib import Path
    import sys

    sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from atlas.palette import run_source_preview
from drawlib import AtlasBuilder, Palette

# 暗底 Tooltip 专用高对比色板：面向深墨板底色 (#161218) 校准明度，呼应 TooltipBuilder 语义色。
TOOLTIP_PALETTE = Palette({
    'w': '#F6F4EE',  # 暖白高光
    's': '#BCC6D4',  # 银蓝亮面
    'S': '#7D8798',  # 中银灰
    'y': '#FFE88A',  # 亮浅金
    'Y': '#F0BE4A',  # 琥珀主金
    'g': '#A87424',  # 古铜暗金
    'c': '#8EEBF7',  # 冰青亮面
    'C': '#46B8D4',  # 湖青主色
    't': '#28748E',  # 暗湖青
    'l': '#A8F28C',  # 嫩亮绿
    'L': '#58C654',  # 纯正翠绿
    'e': '#2F7D34',  # 深森绿
    'p': '#DDB6FF',  # 亮淡紫
    'P': '#A26CEB',  # 魔法中紫
    'v': '#663AA6',  # 传送门深紫
    'r': '#FF968A',  # 珊瑚亮红
    'R': '#E25448',  # 暖正红
    'k': '#8E2E28',  # 暗砖红
    'b': '#DFB178',  # 浅砂木色
    'B': '#A87846',  # 暖木中色
    'd': '#6C4B2B',  # 深木阴影
})

# 放置在 ui_atlas.png 底行空闲区 (y = 112, x = 70..249)，不触碰任何既有槽位。
TOOLTIP_ICONS: tuple[tuple[str, int, tuple[str, ...]], ...] = (
    ('TT_CHANCE', 70, (
        '..........',
        '..yyyyyy..',
        '.yYyyyyYg.',
        '.yYgYYgYg.',
        '.yYyyyyYg.',
        '.yYYggYYg.',
        '.yYgYYgYg.',
        '.gYYYYYYg.',
        '..gggggg..',
        '..........',
    )),
    ('TT_COUNT', 80, (
        '..........',
        '...yYYy...',
        '....gg....',
        '..gYYYYg..',
        '.gYyyYYYg.',
        '.gYyYYYYg.',
        '.gYYYYYYg.',
        '.gYggggYg.',
        '..gggggg..',
        '..........',
    )),
    ('TT_STACK', 90, (
        '..........',
        '...ggggg..',
        '...gYYyg..',
        '..ggYYgg..',
        '.yyyyyyg..',
        '.yYYYYyg..',
        '.yYYYYyg..',
        '.yYYYYYg..',
        '.ggggggg..',
        '..........',
    )),
    ('TT_DIMENSION', 100, (
        '..........',
        '..ssssss..',
        '.sSvvvvSs.',
        '.sSvppvSs.',
        '.sSvPpvSs.',
        '.sSvppvSs.',
        '.sSvpPvSs.',
        '.sSvvvvSs.',
        '..SSSSSS..',
        '..........',
    )),
    ('TT_BIOME', 110, (
        '..........',
        '....ll....',
        '...lLLl...',
        '..lLLLLl..',
        '.eLLLLLLe.',
        '..eeLLee..',
        '....bB....',
        '....bB....',
        '...dBBd...',
        '..........',
    )),
    ('TT_STRUCTURE', 120, (
        '..........',
        '.bbbbbbbb.',
        '.bBBBBBBb.',
        '..bB..Bb..',
        '..bB..Bb..',
        '..bB..Bb..',
        '..bB..Bb..',
        '.bBBBBBBb.',
        '.dddddddd.',
        '..........',
    )),
    ('TT_PLAYER', 130, (
        '..........',
        '...cccc...',
        '..cCCCCc..',
        '..cCCCCc..',
        '...tCCt...',
        '..cCCCCc..',
        '.cCCCCCCc.',
        '.cCCCCCCc.',
        '.tttttttt.',
        '..........',
    )),
    ('TT_TOOL', 140, (
        '..........',
        '...ssss...',
        '..sswwss..',
        '.sS..bws..',
        '....bB.S..',
        '...bB.....',
        '..bB......',
        '.bB.......',
        '.d........',
        '..........',
    )),
    ('TT_ENCHANT', 150, (
        '..........',
        '..pppppp..',
        '.pPPPPPPy.',
        '.pPppPPPp.',
        '.pPppppPp.',
        '.pPPPPPPp.',
        '.vPPvvPPv.',
        '.vwwwwwwv.',
        '..vvvvvv..',
        '..........',
    )),
    ('TT_WEATHER', 160, (
        '..........',
        '....www...',
        '..wwwwws..',
        '.wwwwwwss.',
        '..ssssss..',
        '..........',
        '..c..c..c.',
        '.c..c..c..',
        '.C..C..C..',
        '..........',
    )),
    ('TT_TIME', 170, (
        '..........',
        '...yyyy...',
        '..yYwwYy..',
        '.yYwggwYy.',
        '.yYwggwYy.',
        '.yYwwgYYy.',
        '.yYwwwwYy.',
        '..gYYYYg..',
        '...gggg...',
        '..........',
    )),
    ('TT_LUCK_UP', 180, (
        '..........',
        '..ll...w..',
        '.lLLl.wlw.',
        '..eL.w.l.w',
        '.lLLl..l..',
        '.lLLe..l..',
        '..ee......',
        '...e......',
        '..ee......',
        '..........',
    )),
    ('TT_LUCK_DOWN', 190, (
        '..........',
        '..ll.ll...',
        '.lLLlLLl..',
        '..eLLLe...',
        '.lLLl..r..',
        '.lLLe..r..',
        '..ee.r.R.r',
        '...e..rRr.',
        '..ee...R..',
        '..........',
    )),
    ('TT_MOD', 200, (
        '..........',
        '....cc....',
        '.cccCCcc..',
        '.cCCCCCc..',
        '..cCCCCCc.',
        '..cCCCCCc.',
        '.cCCCCCc..',
        '.cCCCCCc..',
        '.ttttttt..',
        '..........',
    )),
    ('TT_SPECIAL', 210, (
        '..........',
        '....y.....',
        '....Y.....',
        '...yYy....',
        '.yYYwYYy..',
        '...yYy....',
        '....Y.....',
        '....g.....',
        '..........',
        '..........',
    )),
    ('TT_EFFECT', 220, (
        '..........',
        '...ssss...',
        '....ss....',
        '...sPPs...',
        '..spPPPs..',
        '.spPPPPPs.',
        '.sPPppPPs.',
        '.sPPPPvPs.',
        '..SSSSSS..',
        '..........',
    )),
    ('TT_LOCATION', 230, (
        '..........',
        '...yyyy...',
        '..ySwwSy..',
        '.ySwrrwSy.',
        '.ySwrRwSy.',
        '.ySwwSwSy.',
        '.ySwSSwSy.',
        '..gSSSSg..',
        '...gggg...',
        '..........',
    )),
    ('TT_LIGHTBOX', 240, (
        '..........',
        '.yyy..yyy.',
        '.yy....yy.',
        '.y......y.',
        '..........',
        '..........',
        '.y......y.',
        '.yy....yy.',
        '.ggg..ggg.',
        '..........',
    )),
)


def apply(atlas: AtlasBuilder) -> None:
    """将暗底高对比 Tooltip 图标写入 ui_atlas.png 底行空闲区。"""
    for name, u, grid in TOOLTIP_ICONS:
        atlas.place_ascii(name, u, 112, grid, TOOLTIP_PALETTE, expected_size=(10, 10))


if __name__ == '__main__':
    raise SystemExit(run_source_preview('tooltip', apply, bg='#18141B'))
