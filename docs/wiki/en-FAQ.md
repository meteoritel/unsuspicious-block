# FAQ

## Can I add this mod to an existing world?

Yes.

- Temporary river **Shimmers** spawn naturally near players in river biomes, even in previously explored chunks.
- Permanent worldgen panning spots (river **Shimmers** and Nether **Glimmers**) generate in newly explored chunks.
- Unopened loot chests and untouched suspicious blocks can still roll mod loot when first opened or brushed. For structures you have already looted, you can use [Rewind Dust](en-Spark-and-Rewind-Dust) to regenerate them in place.

## Why won't the Archaeological Shovel break a suspicious block?

This is intentional protection against accidental destruction: normal left-clicking does not break vanilla suspicious blocks or trigger vein digging. Hold **Shift (sneak)** to mine one intentionally, or scan it with the Suspicious Reader and **right-click** with the shovel to extract the loot directly.

## Why can't I extract loot from a block my friend scanned?

Scan ownership is tracked per player. Each player must scan a suspicious block with their own Suspicious Reader before extracting it with the Archaeological Shovel.

## Why do some items in the Archaeology Journal show `?`, "Condition needed", or `*`?

- **`?` (Not computed yet)**: After joining a world, the journal displays categories and candidate items immediately while computing probabilities in the background, prioritizing whichever table you have open. Wait a moment for the calculation to finish.
- **`Condition needed` / `Condition unresolved` / `No hit`**: That drop depends on specific world conditions (such as biome, open water, or weather), a tool or enchantment, or higher luck. Open the **Scenario** bar above the grid, switch to the **Scenario** tab (or open the **Widescreen Workbench**) to adjust conditions and **Simulated Loadout**, use **Sync self**, or click **Solve / Recommended setup**.
- **Values with `≈` or `*`**: `≈` indicates a sampled or conditional estimate, while `*` indicates a reference value that omits special world-state or player-state rules; open the **Scenario** tab to inspect which rules were skipped, or click a discovered item card to open **Item Acquisition Details** in the lightbox.

## Where do I find each special mod item?

| Item | Where to Find It |
|---|---|
| **Ancient Coin** | Trail Ruins common suspicious blocks (5%), river panning, digging sand/gravel with Archaeological Shovel (0.3%), Fossil Hunter drops, 100% journal table completion reward |
| **Lost Page** | Trail Ruins rare suspicious blocks (8%), river panning, Fossil Hunter drops |
| **Eye of Cat** | Buried Treasure chests (100% chance for 1) |
| **Specimen Box** | Village Weaponsmith chests (30% chance) |
| **Purrmint Seeds** | 50% bonus drop whenever a Sniffer digs up ancient seeds |
| **Purrmint Sprig** | Shear mature Purrmint growing on farmland (1–3 per harvest; works with Dispensers) |
| **Potion of the Spirit Cat** | Brew mature Purrmint with an Awkward Potion (supports Redstone, Glowstone, Splash, Lingering, and tipped arrows) |
| **Half Carrots / Barely Glued Carrot** | Hidden rainy-day carrot brick surprise drops two carrot halves, which craft with a Honey Bottle |

## What is the rainy-day carrot brick surprise, Half Carrots, and Barely Glued Carrot?

This is a hidden easter egg (with a hidden challenge advancement, "It Should've Been the Biggest One..."):

- **How It Triggers**: Harvest a **fully grown carrot** outdoors **in the rain or thunderstorm** while in **Survival mode** (the player must also be exposed to rain). The trigger chance is **10%** with a **hoe**, or **3%** by hand or with any other tool.
- **What Happens**: Normal carrot drops are reduced by 1 and replaced with **Half Carrot (Leafy Top)**, **Half Carrot (Tip)**, and **1 Brick**. The flying brick deals **3 damage (1.5 hearts) that bypasses armor, Resistance, enchantments, and shields**.
- **Uses**: Both carrot halves are hidden from the Creative inventory by default and can be eaten directly (restoring 2 hunger each), or crafted shapelessly with **1 Honey Bottle** into a **Barely Glued Carrot** (restores 6 hunger / 7.2 saturation, **can be eaten even when full**, and grants **Luck I for 1:00**, **Haste I for 0:15**, and **Regeneration I for 0:15**).

![Crafting a Barely Glued Carrot from two carrot halves and a Honey Bottle](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/wiki/en-recipe-barely-glued-carrot.png)

## Will Rewind Dust overwrite my base if I built inside a structure?

**Yes.** Rewind Dust re-runs world generation rather than restoring a snapshot backup. Any player builds or edits inside the structure's bounding box will be overwritten, and chests/entities will regenerate. Never use it inside a base or storage area.

## How do I report a bug or suggest a feature?

Open an issue on [GitHub Issues](https://github.com/meteoritel/unsuspicious-block/issues) and include:

- Your Minecraft version, loader (Fabric / NeoForge) and version, and Unsuspicious Block version
- Relevant optional mods (such as JEI, Jade, Create, Mekanism, or Lootr)
- Clear reproduction steps and any crash log
- For multiplayer issues, whether the issue happens on the client or the server
