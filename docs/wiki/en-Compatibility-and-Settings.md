# Compatibility and Settings

This page lists optional integrations, default keybindings, and configuration files for Unsuspicious Block `1.6.4`.

## Optional Mod Integrations

### Recipe Viewers

- **JEI** shows crafting and Pottery Wheel recipes, heat sources for Pot Firing, and sherd smelting recipes. Press `U` / `R` on unlocked items in the Archaeology Journal for uses and recipes, or hover over any item in your inventory or JEI and press `C` to search for it in the journal.
- **REI / EMI**: Displays standard crafting and smelting recipes.

### Jade

With **Jade** installed, looking at the following targets shows extra info:

- **Suspicious blocks**: Jade shows the loot you scanned with the Suspicious Reader. For Lootr suspicious blocks, the server must also have Jade installed.
- **Unsuspicious Blocks**: Displays the sealed item and which player sealed it.
- **Unfired Decorated Pots** show firing progress, missing heat, or cooling from rain or water when the server also has Jade installed.
- **Panning Spots**: Displays whether the spot is temporary or permanent and its remaining uses; if Jade is also installed on the server, shows the despawn timer (temporary) or next refill timer (permanent).

### Accessory Slots & Artifacts

- **Trinkets** (Fabric) or **Curios** (NeoForge): Adds accessory slots for the [Archaeology Journal](en-Archaeology-Journal) and [Specimen Box](en-Specimen-Box), and a Charm slot for the [Eye of Cat](en-Eye-of-Cat).
- **Artifacts**: Compatible artifacts stored inside a carried [Specimen Box](en-Specimen-Box) retain their equipped effects.

### Sherd Smelting Integrations (NeoForge Only)

- **Mekanism** Energized Smelters and **Create** Encased Fans can use sherd smelting recipes. See the [Pottery Wheel guide](en-Pottery-Wheel) for pot placement and heat sources.

### Relics

With **Relics** installed on NeoForge, the Archaeology Journal shows relic drops from supported chests and the conditions for finding them. By default, copies of the same relic with different random attributes share one collection entry.

### Lootr

- **Fabric**: The integration activates when Fabric detects Lootr. Version `1.11.37.121` or later is recommended.
- **NeoForge**: The integration requires Lootr `1.21.1-1.11.37.121` (inclusive) to `1.21.1-1.11.38.129` (exclusive). Outside that range, Unsuspicious Block still loads and the startup log explains why the integration is disabled.

**How the journal credits loot**

- **Loot containers**: Even when teammates share an inventory, the [Archaeology Journal](en-Archaeology-Journal) credits you only for the items you take. While tracking is active, taking items from the same batch in several trips updates one log entry and keeps your notes.
- **Decorated pots**: The journal records loot under **Pots** as soon as it generates, before you pick it up.
- **Suspicious blocks**: Each player must scan the block personally. The Archaeological Shovel can only extract loot from the inventory you scanned. Scan again if Lootr regenerates the loot or the loot table changes.

## Default Keybindings

All keybinds can be changed under **Options → Controls → Key Binds → Unsuspicious Block**:

| Key | Action |
|---|---|
| `C` | Open a carried Archaeology Journal, or search a hovered inventory/JEI item |
| `V` | Cycle Suspicious Reader scan level (Single Block / 3×3×3 / 5×5×5 / 7×7×7) |
| `H` | Toggle Suspicious Reader HUD panels |

## In-Game Configuration & File Locations

### 1. World Loot Tracking Rules

Stored per world in `<world>/serverconfig/unsuspiciousblock-loot-tracking.json` (shared between Fabric and NeoForge).

- **How to Edit**: Open **Manage tracked loot tables → World Rules** in the Archaeology Journal, or use the Fabric ModMenu / NeoForge Mods config screen. Requires OP level 2 on dedicated servers or LAN worlds; single-player hosts can edit freely.
- **Form Flow & Immediate Apply**: The form groups rules into Built-in Tracking Rules, Custom Tracking Rules, and collapsible Advanced Settings. Built-in rules cover vanilla archaeology, decorated pots, fishing and Mud Dredging, Buried Treasure, Ancient City and Ice Box, all vanilla village chests (`minecraft:chests/village/`), Fossil Hunter, and Panning by default. Clicking **Apply** opens a colored preview of added, removed, and moved tables; confirming writes and rebuilds the catalog immediately on the server (including while paused in single-player). Disconnects, timeouts, and version conflicts preserve your draft for review.
- **Adjustable Settings**:
  - Enable/disable built-in rules, add prefix or exact table selectors, or exclude specific root tables
  - Log limit per table: default `512` (range `64–4096`)
  - Container tracking timeout: default `6000` ticks (5 minutes; range `600–60000`)
  - Item components ignored for collection progress (includes `relics:data` by default)
  - Black-box sampling (on by default): The journal estimates drop rates for unresolved modded loot rules when you open an affected table. To skip a source, enter one mod namespace or full modifier ID per line in the blacklist.
- You can also edit the JSON file directly and run `/reload` in-game.

### 2. Supplemental Table Names

Custom table names edited or imported via **Manage tracked loot tables → Manage Table Names** are saved per language in `config/unsuspiciousblock/loot_table_lang/<lang>.json` and shared across worlds on the same server instance.

### 3. Panning Settings

- **Fabric**: Global file at `config/unsuspiciousblock/panning.json`.
- **NeoForge**: Per-world file at `<world>/serverconfig/unsuspiciousblock-panning-server.toml` (editable in-game via the NeoForge Mods config screen in single-player).
- **Default Values**:
  - Natural spawn interval: `600` ticks (30s), cap per dimension: `5`, minimum spacing: `32` blocks
  - Natural spot lifetime: `24000–48000` ticks (20–40 min), depleted `3×3` chunk cooldown: `36000` ticks (30 min)
  - Panning hold duration: `100` ticks (5s), uses per spot: `3`
  - Gold Pan luck bonus: `+1.0`, Gold Pan regeneration chance: `0.10` (10%), Obsidian Pan water luck penalty: `1.0`

### 4. Data Pack & Modpack Extensions

Data pack and modpack authors can customize Archaeology Journal behavior via data packs and apply changes with `/reload`:

- **Custom Catalog Categories & Default Tools**: See [Journal Category Format](https://github.com/meteoritel/unsuspicious-block/blob/1.21.1/docs/api/journal-categories.md).
- **Condition Descriptions, Item Variants, Context Priors & NeoForge Modifier Rules**: Supply descriptions for modded loot conditions, choose which item variants track separately, define natural generation priors, and (on NeoForge) declare extra drops and completion rules for Global Loot Modifiers. See [Loot Rule Declarations](https://github.com/meteoritel/unsuspicious-block/blob/1.21.1/docs/api/loot-rule-declarations.md).

## Multiplayer Notes

Both the client and the server must run the same version of the mod. The archaeology catalog and world rules are controlled by the server, while each player's unlock progress and excavation logs are stored per server and do not carry between different servers.
