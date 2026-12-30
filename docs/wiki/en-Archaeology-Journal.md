# Archaeology Journal

The Archaeology Journal records where you found loot and how much you collected. Select a tracked loot table to compare drop chances across locations, equipment, and luck values.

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

- **Welcome page**. Brush a suspicious block or open a loot chest to start. Select your latest discovery to open its log, an item to find it in the grid, or `+N` for the full record. Use `Tab` to move and `Enter` to open. Once you have searchable items, the footer shows your bound lookup key when space allows.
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

The gear badge counts tables that match tracking rules but are missing from the catalog. Open management and select **Pending** to see them.

### Search Prefixes

The button beside the search field shows the active scope. Select it to cycle through **All**, **Place** and **Item**. A prefix sets the scope until you remove it. Click the scope button to remove just the prefix. Clearing the field keeps your chosen scope. Closing search resets it to **All**. Matching discovered items have an outline. If the list is empty, follow the prompt to change the search or show locked entries.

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
- **Corner badges**. A removal badge means a mod removed the item. A crossed-out eye means the simulation excludes its source. Select either badge to inspect the source or see the scenario overview if the source is unclear. Press `Backspace` to return. A star opens a recommended setup. A clover marks items affected by luck.
- **Reading chances**. An item’s chance is the probability of getting at least one in a full draw. “Any” covers all variants. A subtable card shows the chance that the subtable produces loot in a parent draw. Inside the subtable, item chances refer to draws from that subtable. A value of `>99.9%` still allows a miss.
- **Hover over an item** for the scope of its chance, total collected, quantity and conditions. `≈` marks an estimate and `*` a reference value that omits some rules. “No hits” means the sample contained no drops. The item may still drop. Turn on advanced tooltips with `F3+H` for sampling details.
- **Item acquisition details**. Click a discovered item with routes, conditions or effects to see all its routes. Select the control at the end of a long list to expand or collapse it, or use `Tab` and `Enter`. You can also locate the item in the grid or open a recommended setup when available.

![Item Acquisition Details in the widescreen lightbox](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/wiki/en-journal-item-detail.png)

- **Groups & Subtables**: Items drawn from the same tag or injected by the same source mod collapse into group cards (copies of the same Relics item with different random attributes share one collection entry). Child tables referenced by a parent appear as clickable subtable entries showing the chance that the parent draw obtains anything from that subtable. Tables open to their primary roll entry by default.
- **JEI Integration**: With **JEI** installed, unlocked items on the Intro page and item grid support `U` (uses) and `R` (recipes); closing JEI returns you to the journal.

## Scenarios, Simulated Loadout, and Widescreen Workbench

### Grid Top Bar and the Scenario Tab

![Scenario tab showing location controls and branch status](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/intro/journal-scenario-en_us.png)

- **Grid header**. Select the scenario summary to edit the simulation. Loading, calculation, coverage and retry controls appear as needed. The separate mod button opens the integration list. These settings only affect journal simulations.
- **Exclusive Locations & Tri-State Assumptions**: Dimensions, biomes, weather, and time of day are presented as mutually exclusive radio groups. Tables with natural generation priors (such as Ancient City and Buried Treasure) switch between **Natural Spawn** and **Custom**; selecting any specific location switches to Custom and prevents conflicting combinations. Tri-state assumptions with an explicit value can be right-clicked to reset to **Any**.
- **Mod integrations**. Toggles affect only journal simulations. Re-enabling a source restores your selections. Read-only and conflicting sources show their effects and why the toggle is unavailable.

### Simulated Loadout Overlay

Click the tool, luck, or enchantment pills at the top of the **Scenario** tab (or the loadout button) to open **Simulated Loadout** (simulation only; does not alter your actual gear):

![Simulated Loadout overlay with luck thresholds and gear summary](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/wiki/en-journal-loadout.png)

- **Read current gear and location**. Import your location, weather, held tool, enchantments and luck. If some information is missing, follow the prompt to review your simulation settings.
- **Luck Card & Threshold Markers**: Adjust simulated luck from `-5` to `10` using the slider, text box, or quick preset chips. Markers along the track show discovered obtainability thresholds and your player's actual luck.
- **Simulated Gear Summary & Tool/Enchantment Columns**: Updates live as you switch tools or edit enchantments; the enchantment column supports search by name or ID, selected counts, and one-click clearing.

### Widescreen Workbench

Click the expand icon in the top-right corner of the **Scenario** tab to open the **Widescreen Workbench** in the lightbox (switching seamlessly between conditions and item details):

![Widescreen Workbench showing live controls and multi-column branch cards](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/wiki/en-journal-workbench.png)

- **Canvas Controls**: Supports five zoom levels (`50%`–`200%`, or `Ctrl + scroll` centered on the cursor), left-drag panning, and view reset.
- **Branches and sources**. The book opens branches that need setup and excluded branches by default. Select a heading to expand or collapse it, or use the adjacent button to open the full board. Both views list discovered items removed by each source, including read-only sources. Select an item to return to its card.
- **Board controls**. Adjust luck by `±1` or hold `Shift` for `±0.5`. You can also read your location or edit your gear. **Reset conditions and mods** keeps your tool, luck and enchantments. Filter cards by status, source and keyword, solve blocked conditions or enable eligible mods. Use `Tab` and `Shift+Tab` to move between controls and `Enter` to activate one.

## Logs and Coordinates

![Excavation log detail view showing coordinates, loot, and actions](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/intro/journal-log-en_us.png)

Select an entry on the **Log** tab to view items and counts, coordinates, dimension, biome, structure, timestamp, and exact source.

- Group logs by time range, dimension, biome or note status. If loading fails, select **Retry loading log**.
- Open a log entry to write a note (up to 500 UTF-16 units) or copy a `/tp` command back to the site.
- Delete single entries, batch-delete selected entries, clear a table's logs, or clear all logs (deleting logs keeps your unlocked items and advancements intact).
- Configure per-table auto-retention limits or prune old entries immediately; **noted logs are always protected from auto-cleanup**.

## What Unlocks Entries and Progress?

The journal tracks loot tables included in your world’s catalog. **Discovering an item** and **collecting it** can happen at different times.

- **Suspicious blocks**: Scanning with the [Suspicious Reader](en-Reader-and-Shovel) can reveal an item. Your collected total increases when you brush the item out or extract it with the Archaeological Shovel.
- **Loot containers**: Opening a chest or chest minecart can reveal items. Only the amount you take counts toward your total. If the chest generates 5 emeralds and you take 2, the journal credits you with 2.
- **Other sources**: Loot from decorated pots, fishing, [panning](en-Fishing-and-Panning), and mining natural bone blocks with [Fossil Hunter](en-Lost-Pages-and-Enchantments) counts as soon as it generates.

Lootr credits each player separately, even when teammates share a container. See [Lootr integration](en-Compatibility-and-Settings#lootr) for what happens when you take loot in stages or an inventory refreshes.

Unlock every item that counts toward completion in a table and its subtables to reach 100% and earn **1 Ancient Coin**. Each table pays out once.

## Managing Loot Tables and World Rules

Open **Manage tracked loot tables** from the journal's left sidebar to inspect all tracked and untracked tables:

- Filter by **All / Tracked / Untracked / Recently Encountered / Pending**, or search by name or full ID (`namespace:path`). Hover over a name to see its full ID. Copy it from the details pane.
- See whether a table is a **Top-level catalog entry** or **Included through a parent table**, along with matching rules and parent tables.
- With permission (single-player host or server OP level 2), edit **World Rules** to toggle built-in rules, add prefix/exact rules, exclude tables, or adjust collapsible advanced settings. Clicking **Apply** opens a colored preview of added, removed, and moved tables; confirming applies and rebuilds the catalog immediately on the server (including while paused in single-player). Disconnects, timeouts, and version conflicts preserve your draft for review.
- Admins can also edit and import supplemental table names per language (shared across worlds on the server instance; `en_us` must be set first, and resource pack names take priority).

## Multiplayer

Progress, favorites, and logs are saved separately per player. Both client and server must have the same version of the mod installed.
