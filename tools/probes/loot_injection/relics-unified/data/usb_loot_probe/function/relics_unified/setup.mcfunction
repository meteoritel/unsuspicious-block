gamerule doMobSpawning false
gamerule doDaylightCycle false
gamerule doWeatherCycle false
time set 6000
weather clear
fill -5 99 -5 15 99 5 minecraft:stone_bricks
fill -5 100 -5 15 104 5 minecraft:air
fillbiome -5 96 -5 15 108 5 minecraft:plains
setblock 0 100 1 minecraft:chest[facing=north]{LootTable:"minecraft:chests/village/village_cartographer",LootTableSeed:2873L}
setblock 2 100 1 minecraft:chest[facing=north]{LootTable:"minecraft:chests/ancient_city",LootTableSeed:6871L}
setblock 4 100 1 minecraft:chest[facing=north]{LootTable:"minecraft:chests/buried_treasure",LootTableSeed:5219L}
setblock 6 100 1 minecraft:chest[facing=north]{LootTable:"minecraft:chests/end_city_treasure",LootTableSeed:3137L}
setblock 8 100 1 minecraft:chest[facing=north]{LootTable:"minecraft:chests/nether_bridge",LootTableSeed:6173L}
setblock 10 100 1 minecraft:chest[facing=north]{LootTable:"minecraft:chests/bastion_treasure",LootTableSeed:7043L}
setblock 12 100 1 minecraft:chest[facing=north]{LootTable:"minecraft:chests/simple_dungeon",LootTableSeed:3089L}
setblock 14 100 1 minecraft:chest[facing=north]{LootTable:"minecraft:chests/ruined_portal",LootTableSeed:2389L}
setblock 0 100 4 minecraft:chest[facing=north]
