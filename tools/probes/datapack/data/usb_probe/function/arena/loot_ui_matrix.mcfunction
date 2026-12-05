gamerule doDaylightCycle false
gamerule doWeatherCycle false
gamerule doMobSpawning false
gamerule doFireTick false
gamerule keepInventory true
gamerule announceAdvancements false
weather clear
time set 6000
effect clear UsbProbe
clear UsbProbe
fill -8 99 -8 11 99 8 minecraft:stone_bricks
fill -8 100 -8 11 106 8 minecraft:air
fillbiome -8 96 -8 3 112 8 minecraft:plains
fillbiome 4 96 -8 11 112 8 minecraft:desert
setblock 0 100 1 minecraft:chest[facing=north]{LootTable:"usb_probe:archaeology/debug/ui_matrix",LootTableSeed:1L}
setblock -1 100 1 minecraft:chest[facing=north]{LootTable:"usb_probe:archaeology/debug/ui_glm_matrix",LootTableSeed:2L}
setblock 1 100 1 minecraft:suspicious_sand{LootTable:"usb_probe:archaeology/debug/ui_tool_matrix",LootTableSeed:3L}
setblock 6 100 1 minecraft:sandstone
