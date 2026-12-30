# Installation

> Minecraft 1.21.1 · Unsuspicious Block `1.6.4` (development build)

## Requirements

- **Minecraft**: 1.21.1
- **Java**: 21
- **Mod Loader**: Fabric Loader 0.17.0+ or NeoForge 21.1.233+
- **Fabric** requires Fabric API 0.116.x for Minecraft 1.21.1. **NeoForge** requires no extra mods. Both JARs include Meteo's UI Kit.

## Single-Player Installation

1. Set up a matching Fabric or NeoForge profile for Minecraft 1.21.1.
2. Place the Unsuspicious Block `.jar` for your loader into the `mods` folder.
3. For Fabric, also place Fabric API into the `mods` folder.
4. Launch Minecraft 1.21.1 and verify the mod appears in your mod list.

## Multiplayer

Install the **same version** of Unsuspicious Block on the client and server. Update both together so the journal, scanning, extraction, and panning work in multiplayer.

## Optional Integrations

None of the following mods are required:

- **JEI** shows Pottery Wheel recipes, heat sources for Pot Firing, and sherd smelting recipes. Press `U` / `R` on unlocked items in the Archaeology Journal, or hover over an item and press `C` to search for it in the journal.
- **REI / EMI**: View regular crafting and smelting recipes.
- **Jade** displays scanned loot, sealed contents, pot firing status, and panning spot types, remaining uses, and refill/despawn timers.
- **Trinkets** (Fabric) or **Curios** (NeoForge): Adds accessory slots for the Archaeology Journal, Specimen Box, and Eye of Cat.
- **Artifacts**: Allows compatible artifacts stored inside a carried Specimen Box to keep their effects active.
- On NeoForge, **Mekanism** Energized Smelters and **Create** Encased Fans can fire pottery sherds.
- **Relics** (NeoForge): Check the journal for relic drops from supported chests and the conditions for finding them.
- **[Lootr](en-Compatibility-and-Settings#lootr)** (Fabric / NeoForge): Track loot from containers, decorated pots, and suspicious blocks per player. Check the Lootr version for your loader before installing.

## Upgrading or Switching Loaders

Back up your world before upgrading or switching between Fabric and NeoForge.

- **Worlds with Lootr**: Upgrading to `1.6.4` does not import previous scans of Lootr suspicious blocks or tracking records for unclaimed container loot. Scan those blocks again before using the Archaeological Shovel. For existing inventories, tracking resumes with the next batch of loot that Lootr generates.
- **Switching loaders from `1.5.2` or earlier**: Open the world once with the updated mod on the original loader. If the world lacks `serverconfig/unsuspiciousblock-loot-tracking.json`, the mod imports the old tracking rules and log settings into this shared file. Switch loaders after the import.
- **Panning settings**: Fabric uses a global configuration, while NeoForge saves settings per world. Check your values after switching loaders using [Compatibility and Settings](en-Compatibility-and-Settings).
