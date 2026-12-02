gamerule doWeatherCycle false
weather clear
fillbiome -4 96 -4 3 103 3 minecraft:plains
fillbiome -4 96 0 -1 103 3 minecraft:desert
scoreboard objectives add usb_declared dummy
setblock -1 100 0 minecraft:chest{LootTable:"usb_loot_probe:chests/glm_fallback",LootTableSeed:42L}
