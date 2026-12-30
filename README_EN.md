# Unsuspicious Block

[![Minecraft 1.21.1](https://img.shields.io/badge/Minecraft-1.21.1-62B47A?style=flat-square)](https://www.minecraft.net/)
[![Loaders](https://img.shields.io/badge/Loaders-Fabric%20%7C%20NeoForge-3B82F6?style=flat-square)](#requirements--dependencies)
[![Development 1.6.4](https://img.shields.io/badge/Development-1.6.4-F59E0B?style=flat-square)](gradle.properties)
[![Java 21](https://img.shields.io/badge/Java-21-ED8B00?style=flat-square)](#requirements--dependencies)
[![Code License: MIT](https://img.shields.io/badge/Code-MIT-0EA5E9?style=flat-square)](LICENSE.txt)
[![Textures: CC BY 4.0](https://img.shields.io/badge/Textures-CC%20BY%204.0-8B5CF6?style=flat-square)](common/src/main/resources/assets/unsuspiciousblock/textures/LICENSE-CC-BY-4.0.txt)

[简体中文](README.md) · **English** · [Player Wiki](https://github.com/meteoritel/unsuspicious-block/wiki/en-Home) · [CurseForge](https://www.curseforge.com/minecraft/mc-mods/unsuspicious-block) · [Modrinth](https://modrinth.com/mod/unsuspicious-block)

**Unsuspicious Block** expands archaeology in Minecraft `1.21.1` on Fabric and NeoForge. Use the Suspicious Reader to see what’s buried in the gravel, then extract it with the Archaeological Shovel. The Archaeology Journal records where you found each item and how much you collected. It also lets you compare drop chances with different gear and luck values.

![Unsuspicious Block overview showing the Suspicious Reader scanning suspicious blocks with world outlines and HUD details](docs/image/readme/overview.png)

## Getting Started

1. Craft an [Archaeology Journal](docs/wiki/en-Archaeology-Journal.md) with **a book and a brush**. Press `C` while carrying it to open it.
2. Brush suspicious blocks in trail ruins or [pan a river](docs/wiki/en-Fishing-and-Panning.md) for the Ancient Coins you need to craft the Reader.
3. Hold the [Suspicious Reader and Archaeological Shovel](docs/wiki/en-Reader-and-Shovel.md) in opposite hands. Right-click an unscanned suspicious block once to preview the loot and again to extract it. Press `V` to change the scan range and `H` to toggle the scan panels.

Back at your base, copy sherds at the [Pottery Wheel](docs/wiki/en-Pottery-Wheel.md), assemble a pot, and fire it above a heat source. Mature [Purrmint](docs/wiki/en-Purrmint.md) repels creepers and phantoms and attracts cats looking for a place to nap. [Rewind Dust](docs/wiki/en-Spark-and-Rewind-Dust.md) regenerates ruins in place, overwriting player builds inside their bounds.

## Requirements & Dependencies

| Item | Requirement |
|---|---|
| Minecraft | `1.21.1` |
| Development version | `1.6.4` |
| Mod Loader | Fabric Loader `0.17.0+` / NeoForge `21.1.233+` |
| Java | `21` |
| Multiplayer | Required on both client and server (matching versions) |

- **Fabric** requires [Fabric API](https://modrinth.com/mod/fabric-api) 0.116.x for Minecraft 1.21.1.
- **NeoForge**: No additional required mods.
- **UI Library**: Built with [Meteo's UI Kit](https://github.com/meteoritel/meteo-s-ui-kit). Release JARs bundle the library automatically, so players do not need a separate download.

**Lootr integration**: Both Fabric and NeoForge support per-player loot tracking. After upgrading to `1.6.4`, rescan Lootr suspicious blocks. Tracking records for unclaimed loot in existing inventories do not carry over. See [Installation and upgrades](docs/wiki/en-Installation.md) and [Lootr version requirements](docs/wiki/en-Compatibility-and-Settings.md#lootr).

## Documentation & Development

- **Player Guide**: [Getting Started](docs/wiki/en-Getting-Started.md) · [Feature Guides](docs/wiki/en-Home.md) · [Integrations, Keybindings, and Settings](docs/wiki/en-Compatibility-and-Settings.md) · [FAQ](docs/wiki/en-FAQ.md)
- **Data Pack API**: [Journal Category Format](docs/api/journal-categories.md) · [Loot Rule Declarations](docs/api/loot-rule-declarations.md) (Chinese guides with English schema keys)
- **Developer Docs**: [Developer Index](docs/dev/README.md) — `common` / `fabric` / `neoforge` multiloader architecture, subsystem design, SPI contracts, and workflows (in Chinese).
- **Release History**: [Changelog](CHANGELOG.md) — version-by-version additions, changes, and fixes.

### Building from Source

Install **JDK 25** for Gradle and **JDK 21** for compilation and Minecraft. For custom installations, set `JAVA_HOME25` and `JAVA_HOME21` to the respective JDK directories. Run the following command from the repository root (use `.\gradlew.bat build` in Windows PowerShell).

```bash
./gradlew build
```

Gradle resolves Meteo's UI Kit from the remote Maven repository by default. For alpha versions of the library, follow the [UI Kit dependency setup](docs/dev/foundation/architecture.md#45-meteos-ui-kit-依赖环境) to configure a local repository. See the [development workflow](docs/guides/development.md) for environment setup and checks.

## Licensing

- **Source Code**: Licensed under the **MIT License**. See [LICENSE.txt](LICENSE.txt).
- **Original Textures & Source Artwork**: Original textures under `assets/unsuspiciousblock/textures/` and original source artwork in `texture_files/` are licensed under **CC BY 4.0** (Creative Commons Attribution 4.0 International). See [Scope and full license text](common/src/main/resources/assets/unsuspiciousblock/textures/LICENSE-CC-BY-4.0.txt). You may share and adapt these assets, including for commercial use, provided you credit `meteoritel`, retain the copyright and license notices, link to the source and license, and indicate any changes ([Texture source](https://github.com/meteoritel/unsuspicious-block) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)).

## Downloads & Links

- [CurseForge](https://www.curseforge.com/minecraft/mc-mods/unsuspicious-block)
- [Modrinth](https://modrinth.com/mod/unsuspicious-block)
- [GitHub Source Code](https://github.com/meteoritel/unsuspicious-block)
- [Issue Tracker](https://github.com/meteoritel/unsuspicious-block/issues)
- [Meteo's UI Kit](https://github.com/meteoritel/meteo-s-ui-kit)
