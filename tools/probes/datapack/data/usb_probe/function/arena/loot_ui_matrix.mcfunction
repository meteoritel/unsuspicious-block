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
setblock 3 100 1 minecraft:chest[facing=north]{LootTable:"minecraft:chests/desert_pyramid",LootTableSeed:6L}
setblock 4 100 1 minecraft:chest[facing=north]{LootTable:"usb_probe:archaeology/natural_parent",LootTableSeed:7L}
setblock 5 100 1 minecraft:chest[facing=north]{LootTable:"minecraft:chests/nether_bridge",LootTableSeed:8L}
setblock 7 100 1 minecraft:chest[facing=north]{LootTable:"minecraft:chests/end_city_treasure",LootTableSeed:9L}
setblock 8 100 1 minecraft:chest[facing=north]{LootTable:"minecraft:chests/simple_dungeon",LootTableSeed:10L}
setblock 9 100 1 minecraft:chest[facing=north]{LootTable:"minecraft:chests/ruined_portal",LootTableSeed:11L}
setblock 10 100 1 minecraft:chest[facing=north]{LootTable:"minecraft:chests/igloo_chest",LootTableSeed:12L}
