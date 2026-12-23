# Pottery Wheel

The Decorated Pottery Wheel duplicates rare pottery sherds and molds custom four-sided unfired decorated pots, with an interactive preview and hopper automation.

## Crafting the Wheel

Combine the following materials in a crafting table:

- 2 pottery sherds (any type)
- 1 log (any wood)
- 2 wooden fences (any wood)
- 2 wooden planks (any wood)
- 2 cobblestone (or blackstone, cobbled deepslate, etc.)

![Crafting table recipe for the Decorated Pottery Wheel](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/wiki/en-recipe-pottery-wheel.png)

## Interface and Basics

Right-click the wheel to open its 7-slot interface:

- **Top, Left, Right, Bottom slots**: Place pottery sherds or bricks as pattern templates.
- **Clay slot**: Place clay blocks or clay balls.
- **Water slot**: Place a vanilla water bottle (inserting one fills the wheel block's water basin).
- **Output slot**: Collect finished unfired items.

Each cycle takes **8 seconds** (160 ticks). **Pattern sherds and bricks are never consumed**; each craft consumes clay and 1 water bottle, leaving an empty glass bottle.

### 3D Preview & Zoom Lightbox

The preview area on the right shows the resulting pot or sherd:

- Drag across the preview to rotate a decorated pot and inspect all four sides.
- **Click the preview** to open a zoomable, draggable lightbox for closer inspection; press `Esc` or click Close to return.

## Crafting Decorated Pots

1. Place 1 sherd (or **brick** for a blank side) into each of the four pattern slots.
2. Put **1 clay block** or **4 clay balls** in the clay slot and 1 water bottle in the water slot.
3. Collect **1 Unfired Decorated Pot** carrying all four chosen patterns.

![Making an unfired decorated pot with clay, water, and four pottery sherds](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/wiki/en-recipe-unfired-pot.png)

## Duplicating Pottery Sherds

Place the sherd you want to copy into any single pattern slot and **leave the other three pattern slots empty**, then add clay and a water bottle:

- **1 clay block** + 1 water bottle → **4 Unfired Decorated Pottery Sherds**
- **1 clay ball** + 1 water bottle → **1 Unfired Decorated Pottery Sherd**

![Duplicating an Angler Pottery Sherd with a clay block](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/wiki/en-recipe-unfired-sherd.png)

## Firing Finished Pottery

Place an **Unfired Decorated Pot** directly above a magma block, fire, soul fire, a lit campfire or soul campfire, or an active furnace, blast furnace, or smoker. Over **30 seconds** of steady heat, the clay turns pale and the base glows red. The pot finishes in place with its facing and all four patterns intact.

Progress slowly recedes when the heat source goes out or is removed. Rain, waterlogging, or water touching any face of the pot prevents firing even above a heat source and rapidly cools the pot down. Shelter it, clear the water, and keep the heat source lit to resume firing. Picking up the pot keeps the patterns and resets progress.

Smelt an **Unfired Decorated Pottery Sherd** in a furnace to obtain the matching pottery sherd. A blank sherd yields a brick.

![Smelting an unfired sherd into an Angler Pottery Sherd](https://raw.githubusercontent.com/meteoritel/unsuspicious-block/1.21.1/docs/image/wiki/en-recipe-sherd-smelting.png)

- In **JEI**, check Pot Firing for heat sources and Smelting for sherd recipes.
- With **Jade** on both client and server, look at the pot to see its progress or why firing stopped.

## Hopper Automation and Work Modes

### Hopper Sides

- **Top**: Inserts clay and vanilla water bottles
- **Sides**: Inserts sherds, bricks, clay, and water bottles
- **Bottom**: Extracts finished items and empty glass bottles

Upon completion, finished outputs and empty bottles **try to enter a hopper directly underneath first**; otherwise outputs stay in the output slot and the empty bottle returns to the water slot (or drops if water bottles remain stacked).

### Work Status Button

Click the mode button at the top-left of the interface to cycle between:

- **Enabled**: Runs whenever valid inputs are present
- **Disabled**: Pauses processing
- **Redstone Enabled**: Runs only while receiving a redstone signal
