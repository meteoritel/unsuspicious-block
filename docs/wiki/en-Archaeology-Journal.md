# Archaeology Journal

The Archaeology Journal tracks what loot you have found and helps you figure out where undiscovered or conditional items come from, what conditions they require, and how likely they are to drop.

## Crafting and Opening

Combine **1 Book** and **1 Brush** in a crafting grid to craft the Archaeology Journal.

![Crafting an Archaeology Journal with a book and a brush](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/wiki/en-recipe-archaeology-journal.png)

- Right-click the journal in hand to open it.
- Press `C` (default) while carrying it in your inventory, an accessory slot (with Trinkets / Curios), or a [Specimen Box](en-Specimen-Box).
- Hover over any item in your inventory or JEI and press `C` to search the journal by that item's registry ID and jump directly to matching entries.
- Press `Backspace` or your mouse Back button to step backward through your page history; your reading position is saved per world and per player.

## Home Page, Categories, and Four Tabs

Opening the journal lands on the category home page:

![Archaeology Journal category home and welcome stats page](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/intro/journal-overview-en_us.png)

- **Welcome page**. Before your first discovery, an illustration shows how to start exploring and which key to press to look up loot. Once you have a record, the page shows your totals, **Recent Table** and **Recent Loot**. Select the table to open its log or an item to locate it in the grid. Use `Tab` to move and `Enter` to open. Select `+N` to see the full record.
- **Catalog Categories (Left)**: Loads categories and table hierarchies immediately while evaluating drop odds in the background (prioritizing whichever table you are viewing). Built-in tracking covers vanilla archaeology, decorated pots, fishing and Mud Dredging, Buried Treasure, Ancient City and Ice Box, all vanilla village chests, Fossil Hunter, and Panning:
  - **Brushing**: Suspicious block loot tables.
  - **Ruins Chests**: Buried Treasure, Ancient City, village chests, and other structure containers.
  - **Fishing & Dredging**: Vanilla fishing and Mud Dredging drops.
  - **Pots**: Decorated pot loot tables.
  - **Panning**: River Shimmers and Nether Glimmers.
  - **Fossil Gathering**: Bonus drops from the Fossil Hunter enchantment.
  - **Other**: Shown when tracked custom or mod-added tables fall outside the dedicated categories.
- **Four Right-Side Bookmarks**: Selecting a table exposes four tabs—**Intro**, **Journal**, **Log**, and **Scenario**—for switching between discovery progress, the item grid, excavation logs, and the scenario workspace. Clicking a discovered item on the **Intro** tab also jumps straight to it in the grid.

## Catalog, Search, and Item Grid

The catalog supports continuous scrolling, `WASD` / arrow-key navigation, `Shift + Click` to favorite entries, sorting (Default, Name, Unlock Status, Item Count, Favorites, Updated), and a **Hide Locked** toggle.

A badge on the gear tab flags tables that match tracking rules but are missing from the catalog. Hover over the gear for the list. The management page shows the diagnostic command `/usb journal catalog status`.

### Search Prefixes

Use the icon next to the search field to search both locations and items, locations only, or discovered items only. Prefixes take priority. Matching items have an outline. If the list is empty, follow the prompt to clear the search or show locked entries.

| Syntax | Searches by |
|---|---|
| Plain text | Location, table path, full table ID, or the name or registry ID of a discovered item |
| `@text` | Mod or namespace |
| `%text` | Loot table type |
| `$text` | Item name |
| `$#text` | Item tag |

### Item Cards and Item Acquisition Details

![Loot grid showing discovered drop rates and unparsed spoiler protection](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/intro/journal-unlocked-en_us.png)

- **Undiscovered** items share one placeholder. Find an item to reveal its name, odds and requirements.
- **Corner badges** explain dimmed cards. Select the removal badge to find the responsible mod. A crossed-out eye means the source is excluded from this simulation. Select it to find the toggle or restore defaults. A star opens a recommended setup. A clover marks items affected by luck.
- **Reading chances**. Check the header for subtable or preview scope. A variant marker on a card means the number covers all variants. A single value of `>99.9%` still allows a miss.
- **Drop Odds & Tooltip Chips**: Discovered cards show the chance of getting at least one item in a full draw—supporting exact values, bounds intervals, and reference estimates marked with `≈` or `*`. Hovering displays compact summary chips for chance, total acquired, drop count, and luck trend, followed by simplified routes, effects, and source mod labels.
- **Item Acquisition Details Lightbox**: Left-clicking a discovered item that carries routes, conditions, or effects opens **Item Acquisition Details** in the widescreen lightbox, listing all acquisition paths, dimensions, biomes, and structures with buttons to locate the entry in the grid or open a **Recommended setup**.

![Item Acquisition Details in the widescreen lightbox](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/wiki/en-journal-item-detail.png)

- **Groups & Subtables**: Items drawn from the same tag or injected by the same source mod collapse into group cards (copies of the same Relics item with different random attributes share one collection entry). Child tables referenced by a parent appear as clickable subtable entries showing the chance that the parent draw obtains anything from that subtable. Tables open to their primary roll entry by default.
- **JEI Integration**: With **JEI** installed, unlocked items on the Intro page and item grid support `U` (uses) and `R` (recipes); closing JEI returns you to the journal.

## Scenarios, Simulated Loadout, and Widescreen Workbench

### Grid Top Bar and the Scenario Tab

![Scenario tab showing location controls and branch status](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/intro/journal-scenario-en_us.png)

- **Grid header**. Select the scenario summary to edit the simulation. Loading, calculation, coverage and retry controls appear as needed. The separate mod button opens the integration list. These settings only affect journal simulations.
- **Exclusive Locations & Tri-State Assumptions**: Dimensions, biomes, weather, and time of day are presented as mutually exclusive radio groups. Tables with natural generation priors (such as Ancient City and Buried Treasure) switch between **Natural Spawn** and **Custom**; selecting any specific location switches to Custom and prevents conflicting combinations. Tri-state assumptions with an explicit value can be right-clicked to reset to **Any**.
- **Mod Integration Toggles**: Toggle individual mod sources—including Unsuspicious Block's own rules—to compare drop odds in the journal preview. Toggling a mod back on restores its previous selections.

### Simulated Loadout Overlay

Click the tool, luck, or enchantment pills at the top of the **Scenario** tab (or the loadout button) to open **Simulated Loadout** (simulation only; does not alter your actual gear):

![Simulated Loadout overlay with luck thresholds and gear summary](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/wiki/en-journal-loadout.png)

- **Sync self**: Reads your current dimension/biome, weather, held tool, enchantments, and luck in one click.
- **Luck Card & Threshold Markers**: Adjust simulated luck from `-5` to `10` using the slider, text box, or quick preset chips. Markers along the track show discovered obtainability thresholds and your player's actual luck.
- **Simulated Gear Summary & Tool/Enchantment Columns**: Updates live as you switch tools or edit enchantments; the enchantment column supports search by name or ID, selected counts, and one-click clearing.

### Widescreen Workbench

Click the expand icon in the top-right corner of the **Scenario** tab to open the **Widescreen Workbench** in the lightbox (switching seamlessly between conditions and item details):

![Widescreen Workbench showing live controls and multi-column branch cards](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/wiki/en-journal-workbench.png)

- **Canvas Controls**: Supports five zoom levels (`50%`–`200%`, or `Ctrl + scroll` centered on the cursor), left-drag panning, and view reset.
- **Branches and sources**. The book opens branches that need setup and excluded branches by default. Select a heading to expand or collapse it, or use the adjacent button to open the full board. Both views list discovered items removed by each source, including read-only sources. Select an item to return to its card.
- **Board controls**. Adjust luck by `±1` or hold `Shift` for `±0.5`. The sidebar also lets you sync your gear, edit the loadout or reset the simulation. Filter cards by status, source and keyword, solve blocked conditions or enable eligible mods. Use `Tab` and `Shift+Tab` to move between controls and `Enter` to activate one.

## Logs and Coordinates

![Excavation log detail view showing coordinates, loot, and actions](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/intro/journal-log-en_us.png)

The **Log** tab records every completed discovery, including items and counts, coordinates, dimension, biome, structure, timestamp, and exact source.

- Group logs by time range, dimension, biome, or note status.
- Open a log entry to write a note (up to 500 UTF-16 units) or copy a `/tp` command back to the site.
- Delete single entries, batch-delete selected entries, clear a table's logs, or clear all logs (deleting logs keeps your unlocked items and advancements intact).
- Configure per-table auto-retention limits or prune old entries immediately; **noted logs are always protected from auto-cleanup**.

## What Unlocks Entries and Progress?

The following actions unlock catalog entries and create logs:

- Brushing suspicious blocks (or extracting scanned loot with the [Archaeological Shovel](en-Reader-and-Shovel))
- Breaking loot-bearing decorated pots
- Catching fishing loot
- Opening loot containers (including chest minecarts and other storage entities)
- [Panning](en-Fishing-and-Panning) or mining natural bone blocks with [Fossil Hunter](en-Lost-Pages-and-Enchantments)

> Scanning with the [Suspicious Reader](en-Reader-and-Shovel) previews a block's contents, but progress and logs only finalize when you actually collect the loot.

Unlocking every static/integration item in a table reaches 100% completion and grants a one-time reward of **1 Ancient Coin**.

## Managing Loot Tables and World Rules

Open **Manage tracked loot tables** from the journal's left sidebar to inspect all tracked and untracked tables:

- Filter by **All / Tracked / Untracked / Recently Encountered**, or search by name or full ID (`namespace:path`).
- See whether a table is a **Top-level catalog entry** or **Included through a parent table**, along with matching rules and parent tables.
- With permission (single-player host or server OP level 2), edit **World Rules** to toggle built-in rules, add prefix/exact rules, exclude tables, or adjust collapsible advanced settings. Clicking **Apply** opens a colored preview of added, removed, and moved tables; confirming applies and rebuilds the catalog immediately on the server (including while paused in single-player). Disconnects, timeouts, and version conflicts preserve your draft for review.
- Admins can also edit and import supplemental table names per language (shared across worlds on the server instance; `en_us` must be set first, and resource pack names take priority).

## Multiplayer

Progress, favorites, and logs are saved separately per player. Both client and server must have the same version of the mod installed.
