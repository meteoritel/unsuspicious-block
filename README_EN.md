# Unsuspicious Block

[![Minecraft 1.21.1](https://img.shields.io/badge/Minecraft-1.21.1-62B47A?style=flat-square)](https://www.minecraft.net/)
[![Loaders](https://img.shields.io/badge/Loaders-Fabric%20%7C%20NeoForge-3B82F6?style=flat-square)](#requirements--dependencies)
[![Version 1.6.1](https://img.shields.io/badge/Baseline-1.6.1-F59E0B?style=flat-square)](CHANGELOG.md)
[![Java 21](https://img.shields.io/badge/Java-21-ED8B00?style=flat-square)](#requirements--dependencies)
[![Code License: MIT](https://img.shields.io/badge/Code-MIT-0EA5E9?style=flat-square)](LICENSE.txt)
[![Textures: CC BY 4.0](https://img.shields.io/badge/Textures-CC%20BY%204.0-8B5CF6?style=flat-square)](common/src/main/resources/assets/unsuspiciousblock/textures/LICENSE-CC-BY-4.0.txt)

[简体中文](README.md) · **English** · [Player Wiki](https://github.com/meteoritel/unsuspicious-block/wiki/en-Home) · [CurseForge](https://www.curseforge.com/minecraft/mc-mods/unsuspicious-block) · [Modrinth](https://modrinth.com/mod/unsuspicious-block)

**Unsuspicious Block** is an archaeology exploration and discovery mod for Minecraft `1.21.1` (Fabric / NeoForge). Built around a scan-first, excavate-fast workflow, it adds tools to inspect and extract suspicious blocks, an Archaeology Journal for simulating drop odds and logging coordinates, plus river and Nether panning, pottery crafting, ancient plants, and structure regeneration.

![Unsuspicious Block overview showing the Suspicious Reader scanning suspicious blocks with world outlines and HUD details](docs/image/readme/overview.png)

## Core Features

### Exploration & Discovery

- **[Archaeology Journal](https://github.com/meteoritel/unsuspicious-block/wiki/en-Archaeology-Journal)**: Categorizes tracked loot tables and parent-child hierarchies, simulates drop odds across custom conditions, enchantments, and luck, and logs excavation coordinates and history.
- **[Suspicious Reader & Archaeological Shovel](https://github.com/meteoritel/unsuspicious-block/wiki/en-Reader-and-Shovel)**: Scan and highlight suspicious blocks and unopened loot containers with HUD summaries and target details, then extract scanned loot or clear surrounding sand safely.
- **[Eye of Cat](https://github.com/meteoritel/unsuspicious-block/wiki/en-Eye-of-Cat)**: Carry it in your inventory or a Charm slot to reveal full enchanting table candidates, anvil cost breakdowns, and grindstone previews.
- **[Specimen Box](https://github.com/meteoritel/unsuspicious-block/wiki/en-Specimen-Box)**: A five-slot portable container that keeps carried utilities, compatible artifacts, and Totems of Undying active while inside your inventory.

### Gathering, Crafting & World Features

- **[Lost Pages & Enchantments](https://github.com/meteoritel/unsuspicious-block/wiki/en-Lost-Pages-and-Enchantments)**: Smith excavated Lost Pages into enchanted books carrying four dedicated enchantments for dredging, shearing, brushing, and fossil mining.
- **[Fishing & Panning](https://github.com/meteoritel/unsuspicious-block/wiki/en-Fishing-and-Panning)**: Dredge biome-specific shipwreck loot from open water, or use Copper, Gold, and Obsidian Pans at river Shimmers and Nether lava Glimmers.
- **[Decorated Pottery Wheel](https://github.com/meteoritel/unsuspicious-block/wiki/en-Pottery-Wheel)**: Duplicate pottery sherds and mold custom four-sided decorated pots using clay and water bottles, complete with a 3D preview lightbox and hopper automation.
- **[Unsuspicious Blocks](https://github.com/meteoritel/unsuspicious-block/wiki/en-Unsuspicious-Blocks)**: Seal any item inside sand or gravel disguised as a suspicious block for hidden stashes or mapmaking.
- **[Purrmint](https://github.com/meteoritel/unsuspicious-block/wiki/en-Purrmint)**: An ancient plant unearthed by Sniffers or river panning whose mature and potted forms repel Creepers and Phantoms through walls and block natural Phantom spawns inside its radius.
- **[Spark Dust & Rewind Dust](https://github.com/meteoritel/unsuspicious-block/wiki/en-Spark-and-Rewind-Dust)**: Process Torchflowers into furnace fuel, or craft Rewind Dust to regenerate naturally generated structures in place (resetting chests, traps, and spawners; overwrites player edits inside the structure bounds).

## Requirements & Dependencies

| Item | Requirement |
|---|---|
| Minecraft | `1.21.1` |
| Current Baseline | `1.6.1` |
| Mod Loader | Fabric Loader `0.17.0+` / NeoForge `21.1.221+` |
| Java | `21` |
| Multiplayer | Required on both client and server (matching versions) |

- **Fabric**: Requires [Fabric API](https://modrinth.com/mod/fabric-api).
- **NeoForge**: No additional required mods.
- **UI Library**: Built with [Meteo's UI Kit](https://github.com/meteoritel/meteo-s-ui-kit) (`0.1.0-rc1`). Release JARs bundle the library automatically, so players do not need a separate download.

## Optional Mod Integrations

| Category | Supported Mods | Integration |
|---|---|---|
| Recipe Viewers | **JEI** / **REI** / **EMI** | Displays crafting and smelting recipes; JEI adds a Decorated Pottery Wheel category and two-way keybind lookups between inventory, JEI, and the Archaeology Journal (`U` / `R` / `C`) |
| World Tooltips | **Jade** | Shows loot inside scanned suspicious blocks, sealed Unsuspicious Block details, and panning spot type, remaining uses, and timers |
| Accessory Slots | **Trinkets** (Fabric) / **Curios** (NeoForge) | Adds accessory slots for the Archaeology Journal and Specimen Box, plus a Charm slot for the Eye of Cat |
| Artifact & Relic Mods | **Artifacts** / **Relics** | Compatible Artifacts remain active inside a carried Specimen Box; open-water Mud Dredging has a 2% chance to drop a Relics item |
| Pottery Firing (NeoForge Only) | **Mekanism** (`10.7.19+`) / **Create** (`6.0.10`) | Energized Smelters and Encased Fans fire unfired sherds and pots while preserving their patterns (Create supports bulk smelting) |
| Shared Loot (NeoForge Only) | **Lootr** | Attributes discovered items to each player's own journal and binds Archaeological Shovel extraction to the scanned inventory |

For full integration details, default keybindings, and config file locations, see [Compatibility and Settings](https://github.com/meteoritel/unsuspicious-block/wiki/en-Compatibility-and-Settings) on the Wiki.

## Documentation & Development

- **Player Guide**: [Player Wiki](https://github.com/meteoritel/unsuspicious-block/wiki/en-Home) — installation, getting started, feature guides, and FAQ (source files in [docs/wiki/en-Home.md](docs/wiki/en-Home.md)).
- **Data Pack API**: [Journal Category Format](docs/api/journal-categories.md) — external category rules for data pack and modpack authors (Chinese guide with English schema keys).
- **Developer Docs**: [Developer Index](docs/dev/README.md) — `common` / `fabric` / `neoforge` multiloader architecture, subsystem design, SPI contracts, and workflows (in Chinese).
- **Release History**: [Changelog](CHANGELOG.md) — version-by-version additions, changes, and fixes.

### Building from Source

Requires **JDK 21**. Run Gradle from the repository root to build all modules:

```bash
./gradlew build
```

On Windows PowerShell, run `.\gradlew.bat build`. The UI library dependency is resolved automatically from the project's remote Maven repository. See [Architecture Overview](docs/dev/foundation/architecture.md) and [Development Workflow](docs/guides/development.md) for multiloader build details.

## Licensing

- **Source Code**: Licensed under the **MIT License**. See [LICENSE.txt](LICENSE.txt).
- **Original Textures & Source Artwork**: Original textures under `assets/unsuspiciousblock/textures/` and original source artwork in `texture_files/` are licensed under **CC BY 4.0** (Creative Commons Attribution 4.0 International). See [Scope and full license text](common/src/main/resources/assets/unsuspiciousblock/textures/LICENSE-CC-BY-4.0.txt). You may share and adapt these assets, including for commercial use, provided you credit `meteoritel`, retain the copyright and license notices, link to the source and license, and indicate any changes ([Texture source](https://github.com/meteoritel/unsuspicious-block) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)).

## Downloads & Links

- [CurseForge](https://www.curseforge.com/minecraft/mc-mods/unsuspicious-block)
- [Modrinth](https://modrinth.com/mod/unsuspicious-block)
- [GitHub Source Code](https://github.com/meteoritel/unsuspicious-block)
- [Issue Tracker](https://github.com/meteoritel/unsuspicious-block/issues)
- [Meteo's UI Kit](https://github.com/meteoritel/meteo-s-ui-kit)
