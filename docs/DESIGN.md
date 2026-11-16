# Map to Map Bus: riding to maps outside the save's world

## Goal

At any bus stop, the player picks a destination from every map they have installed and enabled: vanilla Kentucky or any map mod. They arrive in the same save with the same character.

- Players don't make merged map files.
- Map makers do nothing unless they want named stops.

## Why plain Lua can't do it

- **A save loads one world.** At load, the game reads the save's map list into `Core.gameMap`, a string like `Springfield, Missouri;Muldraugh, KY`. It is stored in `map_ver.bin` as the world version followed by the map list. Then `MapFiles` loads every lot folder in that list and its `lots=` chain.
- **Other maps don't exist in that save.** A map outside that list has no cells, so a teleport into it lands in nothing.
- **Many standalone maps overlap.** They are built at cell 0,0, the same cells as vanilla Kentucky. Simply adding them to the list would mix two maps on the same cells.

## What the game's Java gives us (checked in 42.22.2 `projectzomboid.jar`)

- **`zombie.iso.MapFiles`, one per lot folder.**
  - It has its own `minX/minY/maxX/maxY` cell bounds and a priority.
  - `createLotHeader` reads the cell from the file name (`X_Y.lotheader`).
  - The lot files are kept in `infoFileNames` under keys like `world_X_Y.lotpack` and `chunkdata_X_Y.bin`, each pointing to a real file path.
- **Lots are only read through `MapFiles`.** `IsoLot` and `IsoMetaGrid` read lots only via `getLotHeader(cellX, cellY)` and those keys.
- **Room and building rectangles are cell-local**; `tools/shift_world.py` relies on the same fact.
- **The folder list** comes from `MapFiles.getLotDirectories()`, which splits `Core.gameMap` on `;`.

So one map folder can be **mounted at a cell offset in memory**: shift its header cells, bounds and file keys by (dx, dy), while the files on disk stay as they are.

## Design: mounted maps (Java, through ZombieBuddy, as Springfield already does)

1. **Mounts belong to the save.**
   - The file `<save>/MapToMapBus/mounts.txt` lists one map folder and its cell offset per line.
   - At world load, a patch on `MapFiles.getLotDirectories` adds the mounted folders after the save's own maps.
   - A patch on `createLotHeader`, `load` and `getLotHeader` applies each folder's offset.
2. **Offset 0 whenever possible.**
   - A map whose cells don't touch anything already loaded mounts where it was built. Its own Lua, which often holds literal coordinates, then keeps working. Springfield after `shift_world.py` (cells 150+) and vanilla Kentucky (cells 0–77) are an example.
   - Only an overlapping map is moved. It goes into the next free block on a fixed grid, so the offset never changes for that save.
3. **The first ride to a new map** goes like this:
   - The ticket office takes the fare.
   - It writes the mount and a pending arrival (map, stop, offset) to the save.
   - The game saves and reloads behind the "Riding the Slow Hound…" screen.
   - On load, the pending arrival teleports the rider.

   Rides to maps already mounted, or already in the save's world, teleport with no reload, as today.
4. **Every coordinate reader shifts with the mount**, for maps moved off 0:
   - zones (`objects.lua` → `IsoMetaGrid`)
   - world map and streets (`worldmap.xml(.bin)`, `streets.xml`)
   - map annotations
   - basements
   - the destination list (map centers and spawn points, plus registered stops)

   Each one is a small, separate patch. They aren't needed at offset 0.
5. **Destination list.** The game's own map list (`getMapDirectoryTable()` and the map groups) gives every installed and enabled map, including vanilla. Each map offers:
   - its registered stops, if it has any
   - otherwise its spawn regions and map center

## Without ZombieBuddy

The mod still runs. It offers only maps already in the save's world (add-on maps of Kentucky, or towns of the current map), and says so in the stop menu.

## Multiplayer

A server can't reload one player's world. On a server, mounts are fixed at start: admins list the maps, and the same mount file is read. Riders then teleport with no reload. Adding a mount during play is single-player only.

## Risks to prove first, in this order

1. **Adding to the map list.** Does a save load correctly after its list in `map_ver.bin` gets a second, non-overlapping world? To test: Springfield after the shift plus Kentucky, offset 0, no Java beyond the list change.
2. **Moving one map.** Does mounting at an offset render, path, save and reload correctly? To test: patch only lots, on a small map.
3. **Saving and reloading** from Lua in the middle of a ride.
4. **Zones and the world map at an offset.**

## Test 1 result (2026-11-16): passed

- **Setup:**
  - A copy of a Kentucky-only save from 2026-11-09 (`Saves/Rising/MTMB-spike-KY+Springfield`).
  - `Springfield, Missouri;` put in front of its `map_ver.bin` list.
  - `mods.txt` set to ZombieBuddy, SpringfieldMO and a test mod.
  - Springfield already shifted to cells 150+.
- **What happened:**
  - The save loaded with all 12 folders in `getLotDirectories()`.
  - Springfield's lot headers loaded beside Kentucky.
  - A teleport to Park Central Square (51740, 47543) showed Springfield's streets.
  - No Java was needed; offset 0, only the list changed.
- **Still to check:**
  - Zones. The check one second after the teleport read `DeepForest` before the chunk had streamed in, so check again after a wait.
  - Memory. The game used about 18 GB with both maps loaded.
- **What this means:** for maps that don't overlap, "mount" is just adding a folder to the save's map list and reloading. The Java offset patch is only needed for maps that overlap.
- **Next test:**
  - Can Lua change the list itself? `getWorld():setMap(list)`, then save, then reload.
  - If the game writes `Core.gameMap` back to `map_ver.bin` on save, rides to maps that don't overlap need no Java at all.

## Build order

1. Spike for risk 1.
2. Mount file and `getLotDirectories` patch.
3. Lot offset patch.
4. Reload ride.
5. Destination picker for every installed map.
6. Zone and world map patches.
7. Multiplayer mounts.
