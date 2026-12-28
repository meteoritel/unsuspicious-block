# Unsuspicious Block

[![Minecraft 1.21.1](https://img.shields.io/badge/Minecraft-1.21.1-62B47A?style=flat-square)](https://www.minecraft.net/)
[![Loaders](https://img.shields.io/badge/Loaders-Fabric%20%7C%20NeoForge-3B82F6?style=flat-square)](#requirements--dependencies)
[![Version 1.6.2](https://img.shields.io/badge/Baseline-1.6.2-F59E0B?style=flat-square)](CHANGELOG.md)
[![Java 21](https://img.shields.io/badge/Java-21-ED8B00?style=flat-square)](#requirements--dependencies)
[![Code License: MIT](https://img.shields.io/badge/Code-MIT-0EA5E9?style=flat-square)](LICENSE.txt)
[![Textures: CC BY 4.0](https://img.shields.io/badge/Textures-CC%20BY%204.0-8B5CF6?style=flat-square)](common/src/main/resources/assets/unsuspiciousblock/textures/LICENSE-CC-BY-4.0.txt)

[简体中文](README.md) · **English** · [Player Wiki](https://github.com/meteoritel/unsuspicious-block/wiki/en-Home) · [CurseForge](https://www.curseforge.com/minecraft/mc-mods/unsuspicious-block) · [Modrinth](https://modrinth.com/mod/unsuspicious-block)

**Unsuspicious Block** is an archaeology exploration and discovery mod for Minecraft `1.21.1` (Fabric / NeoForge). Built around a scan-first, excavate-fast workflow, it adds tools to inspect and extract suspicious blocks, an Archaeology Journal for simulating drop odds and logging coordinates, plus river and Nether panning, pottery crafting, ancient plants, and structure regeneration.

![Unsuspicious Block overview showing the Suspicious Reader scanning suspicious blocks with world outlines and HUD details](docs/image/readme/overview.png)

## Requirements & Dependencies

| Item | Requirement |
|---|---|
| Minecraft | `1.21.1` |
| Current Baseline | `1.6.3` |
| Mod Loader | Fabric Loader `0.17.0+` / NeoForge `21.1.233+` |
| Java | `21` |
| Multiplayer | Required on both client and server (matching versions) |

- **Fabric** requires [Fabric API](https://modrinth.com/mod/fabric-api) 0.116.x for Minecraft 1.21.1.
- **NeoForge**: No additional required mods.
- **UI Library**: Built with [Meteo's UI Kit](https://github.com/meteoritel/meteo-s-ui-kit). Release JARs bundle the library automatically, so players do not need a separate download.

## Documentation & Development

- **Player Guide**: [Player Wiki](https://github.com/meteoritel/unsuspicious-block/wiki/en-Home) — installation, getting started, feature guides, and FAQ (source files in [docs/wiki/en-Home.md](docs/wiki/en-Home.md)).
- **Data Pack API**: [Journal Category Format](docs/api/journal-categories.md) — external category rules for data pack and modpack authors (Chinese guide with English schema keys).
- **Developer Docs**: [Developer Index](docs/dev/README.md) — `common` / `fabric` / `neoforge` multiloader architecture, subsystem design, SPI contracts, and workflows (in Chinese).
- **Release History**: [Changelog](CHANGELOG.md) — version-by-version additions, changes, and fixes.

### Building from Source

Install **JDK 25** for Gradle and **JDK 21** for compilation and Minecraft. For custom installations, set `JAVA_HOME25` and `JAVA_HOME21` to the respective JDK directories. Run the following command from the repository root to build all modules.

```bash
./gradlew build
```

Follow the [UI Kit dependency setup](docs/dev/foundation/architecture.md#45-meteos-ui-kit-依赖环境) to build in PowerShell. Alpha versions require a local Maven repository. See the [development workflow](docs/guides/development.md) for environment setup and checks.

## Licensing

- **Source Code**: Licensed under the **MIT License**. See [LICENSE.txt](LICENSE.txt).
- **Original Textures & Source Artwork**: Original textures under `assets/unsuspiciousblock/textures/` and original source artwork in `texture_files/` are licensed under **CC BY 4.0** (Creative Commons Attribution 4.0 International). See [Scope and full license text](common/src/main/resources/assets/unsuspiciousblock/textures/LICENSE-CC-BY-4.0.txt). You may share and adapt these assets, including for commercial use, provided you credit `meteoritel`, retain the copyright and license notices, link to the source and license, and indicate any changes ([Texture source](https://github.com/meteoritel/unsuspicious-block) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)).

## Downloads & Links

- [CurseForge](https://www.curseforge.com/minecraft/mc-mods/unsuspicious-block)
- [Modrinth](https://modrinth.com/mod/unsuspicious-block)
- [GitHub Source Code](https://github.com/meteoritel/unsuspicious-block)
- [Issue Tracker](https://github.com/meteoritel/unsuspicious-block/issues)
- [Meteo's UI Kit](https://github.com/meteoritel/meteo-s-ui-kit)
