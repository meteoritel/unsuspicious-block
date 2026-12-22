# Purrmint

Purrmint is an ancient plant whose mature flowers and potted variants create a protective aura through walls that keeps Creepers and Phantoms away from the area and anyone standing inside it.

## Obtaining and Growing

- **Finding Seeds**: Whenever a Sniffer digs up ancient seeds, there is an extra **50%** chance for it to also uncover 1 **Purrmint Seeds** item (vanilla Torchflower and Pitcher Pod drops are unchanged).
- **Farming**: Plant Purrmint Seeds on farmland. They grow naturally over time, can be fertilized with bone meal, and can be pollinated by bees carrying pollen.
- **Harvesting**: Breaking an immature crop returns the seeds; breaking a fully grown Purrmint drops the mature plant itself, which you can place anywhere or put into a vanilla flower pot as **Potted Purrmint**.
- **Shearing Sprigs**: Using Shears (including modded shear tools that follow vanilla shear conventions, as well as Dispensers loaded with shears) on a mature Purrmint growing **on farmland** drops **1–3 Purrmint Sprigs** and reverts the plant back to **growth stage 1** so it can regrow. Mature Purrmint placed off farmland or inside a flower pot cannot be sheared. One Purrmint Sprig crafts shapelessly into 1 Purple Dye and can be composted in a Composter (**65%** chance, matching vanilla flowers).

![One Purrmint Sprig crafts into one Purple Dye](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/wiki/en-recipe-purrmint-sprig-to-purple-dye.png)

## Potion of the Spirit Cat & Catfooted

### Brewing Recipes

Brew harvested **mature Purrmint** (not seeds or sprigs) with an **Awkward Potion** in a Brewing Stand to make a **Potion of the Spirit Cat**:

- **Potion of the Spirit Cat (Base)**: Awkward Potion + mature Purrmint → **Catfooted I (3:00)**
- **Extended**: Add **Redstone Dust** → **Catfooted I (8:00)**
- **Enhanced**: Add **Glowstone Dust** → **Catfooted II (1:30)**
- **Variants**: Follows vanilla potion crafting for **Splash** (Gunpowder) and **Lingering** (Dragon's Breath) potions, as well as **Arrows of Catfooted**.

### Catfooted Effect

| Level | Safe Fall Bonus | Fall Damage Reduction | Silence & Vibration Suppression |
|---|---|---|---|
| **Catfooted I** | `+3` blocks (damage starts beyond 6 blocks) | **50%** reduction | Walking, sneaking, jumping, landing, swimming, and gliding are completely silent when **not sprinting**, suppressing movement vibrations from Sculk Sensors and Wardens. |
| **Catfooted II** | `+3` blocks (damage starts beyond 6 blocks) | **80%** reduction | Remains completely silent and suppresses movement and landing vibrations **even while sprinting**. |

## Protective Area

Mature Purrmint and Potted Purrmint provide the exact same protection (seedlings and empty flower pots have no effect):

- **Area of Effect**: Covers a `17×17×17` cube centered on the plant or pot (8 blocks outward along every axis). The aura **passes through walls**, and overlapping Purrmint plants merge into one continuous protected zone.
- **Repelling Creepers & Phantoms**: Vanilla Creepers and Phantoms avoid movement destinations and attack targets inside the protected zone, routing around it instead. If one is already chasing you when you step inside, its next pathfinding or flight update drops aggro and cancels swelling or swooping attacks aimed at you.
- **Phantom Spawning Protection**: Natural Phantom spawning skips any player whose feet are inside a Purrmint aura (players outside the zone can still trigger Phantom spawns).

## Visiting cats

Leave a dry, level space beside a mature plant or a flower pot containing Purrmint. Wild cats and **tamed cats ordered to sit** within the aura may wander over. Cats set to follow stay with their owner. Wild cats give priority to avoiding players, following food and hunting. The scent travels through walls, but the cat still needs a path to the plant.

Watch for two little sniffs and a cheek rub. Some cats go back for a second rub. Each completed rub against **mature Purrmint on farmland** has a **5%** chance to knock loose **1 Purrmint Sprig**. The plant stays fully grown.

The cat then picks a sleeping pose at random. During a thunderstorm, cats only settle down under cover. A glass roof works too.

- **Loafing (25–45 seconds)** cats sometimes flick an ear or nod off with a little sleep bubble on their nose.
- Cats **resting their chin on their paws (40–65 seconds)** sweep the ground with the tip of their tail. A tiny leaf floats up when they sniff during a slow blink.
- **Side sleepers (50–85 seconds)** have a lilac Z drifting up beside their ears. Sometimes they stretch their front paws out, hold for a moment, then curl them back in.

A resting wild cat lets you approach. Feed it one raw cod or raw salmon for a **100% chance of taming it**. Taming ends the nap.

Calling a cat to follow, removing the plant or hurting the cat also interrupts the nap. Cats that finish their nap and get up on their own **recover all their health**. Wild cats resume their usual activities, and tamed cats sit down beside the plant. Cats wait **2–4 minutes** before considering another visit.

## Practical Limits

- Inside/outside checks use the **block at a player's or mob's feet**, and the aura remains active as long as the chunk containing the Purrmint is loaded.
- Mobs already inside the zone can walk or fly out on their own; the aura does not push mobs out physically.
- Repulsion affects voluntary movement and targeting. Knockback, water currents or falling can still carry mobs inside, and Creepers manually ignited with flint and steel continue their vanilla fuse.
