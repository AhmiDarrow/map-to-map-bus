# Map to Map Bus: design

## How it works now

The sections after this one are the history: first a reload-based design, then the measurements that led to the live mount.

- **At load (`Bounds`, `PatchCreateStep1`).** The world grid is widened to cover every enabled map's cells. Native pathfinding, zombie population and physics are sized from it once, so a map added later already has slots. `VisitedFix` rewrites `map_visited.bin` for the new bounds and keeps explored areas.
- **Routes (Lua `MapToMapBus_Core`).** Lines have a kind: `express` (hub to hub, between maps; every stop with `hub = true` is on it), `local` (within a map, between the stops listing it), `link` (between maps, the stops listing it), `any` (mods' lines). `routes(from, to, line)` is the one rule `destinations` and `canRide` share. Automatic stops get the same shape (`addAutoStops`).
- **Booths and the parked bus (server `MapToMapBus_Sites`).** Every in-game minute, for stops near a player:
  - A stop with no booth gets one: at its registered spot (checked again, wrecks in the bay cleared, a used car waited for), else from a search of the loaded ground (booth off the road, bay on a street, curb preferred).
  - The stop moves to the booth's kerb.
  - The due line's bus is placed or taken away.
  - All of it is recorded in global ModData, which is sent to clients on change.
  - Tiles come from `tools/make_tiles.py`.
- **The ticket office (server `MapToMapBus_Server`).**
  - It checks the route, the timetable and the distance to the stop, then takes the line's fare and issues a ticket.
  - The client closes the ticket at the end of the ride, or asks for a refund once if the ride failed.
  - A second ticket is refused while one is open.
  - Bus news is broadcast when a line's bus pulls in.
- **The ride (client `MapToMapBus_Client`).** The client puts up `RideScreen` and keeps the rider a ghost with god mode. A destination that isn't loaded is mounted:
  - `LiveMount.start` parses its lot headers into a scratch grid on worker threads, using the game's own `MetaGridLoaderThread.loadCell`. `ZoneFile` reads its `objects.lua` on another worker. `prepareRooms` then indexes the new cells' rooms into their chunks, still off the game thread.
  - `LiveMount.commit` runs on the game thread while chunk streaming waits (`PatchChunkLoad`). It registers the lot files, puts the cells in the grid, adds the buildings, adds the map to the save's map list, and runs `processZones`. There `ZoneImport` registers the preread zones directly, including the kinds vanilla registers only at load, plus room tones, spawn origins and street nav zones. It also drops duplicate parking stalls in one pass.
  - A failed commit is taken back, and preread data is dropped (generation counters guard every worker).
  - Zombie density goes to the native population code on a background thread.
- **Arrival.**
  - Teleport, landing on the booth's kerb.
  - The ride toll, and `Clock.advance` by the trip's hours (both sandbox options).
  - The rider stays protected until the screen is down (`Api.screenUp`), then for the arrival grace.
  - The screen stays up at least the sandbox minimum, and fades at once after a failure.
- **Leaving the world mid-ride.** `PatchIngameExit` drops the screen and any mount in progress.
- **Measured** (Springfield, 7,425 cells, into a Kentucky save, 2026-11-17): game thread held 1,716 ms at arrival (zones 471 ms, of which 352 ms registering; buildings and rooms 1,027 ms; adjacent rooms and alarms 169 ms). Zone reading took 593 ms off-thread. Room indexing has since moved off the game thread; the next run will show the new total.
- **Still open.** Loading only the current map per save (keeping the other maps' state in a side file). Basement placement for mounted maps (vanilla places basements once per save). Overlapping maps are moved apart in memory by `Relocate`; the README covers that.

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

## Java mount, in-game test 3 (2026-11-16): a full ride passed

- **Setup:** a fresh copy of the Kentucky-only save (`Rising/MTMB-test3-KY`), with ZombieBuddy, SpringfieldMO and MapToMapBus (jar approved). A test helper kept the bus at the stop and started the player at the Muldraugh stop.
- **What happened:** the player rode the Slow Hound from Muldraugh to Springfield's Park Central Square.
  1. The ticket office took the fare.
  2. Java `addMaps` put `Springfield, Missouri` at the front of the save's map list.
  3. The game saved and quit.
  4. The main menu loaded the same save again by itself.
  5. `ZoneImport` (hooked on `IsoMetaGrid.processZones`) found Springfield had no saved zones and imported 147,922 zones of the kinds a load wipes.
  6. The player arrived at 51743, 47543.
- **Bugs found and fixed on the way:**
  - In single player `sendServerCommand` does nothing, so the ticket office now replies through `triggerEvent("OnServerCommand", ...)`.
  - `LuaCaller.pcallvoid` has several three-argument overloads; Java now picks the one taking (KahluaThread, Object, Object).
  - `HaloTextHelper.addText(player, text, color)` does not exist in Build 42; the calls now use `addGoodText` and `addBadText`.
- **Not yet confirmed in game:** parked cars in Springfield. Parking stalls are vehicle zones, which `getZonesAt` does not list.
- **What players see:** going back to the main menu reloads every mod's Lua, which took minutes with 192 mods, and then Springfield loads. The ride screen has to cover all of it; see "Loading screen" in the plan.

## Findings about Build 42 maps

- **Biome maps decide forest, town and farm areas.** Build 42 takes them from per-map biome images (`media/maps/<map>/maps/biomemap_X_Y.png`), not from `objects.lua`; vanilla's Lua loader skips those zone kinds. It also fills a map's empty ground squares with generated terrain from them.
- **A map with no biome images is forest everywhere.** Springfield has none, so its empty ground gets generated forest in every save. That is Springfield's to fix, not the bus mod's.

## Fast switchover (test 4, 2026-11-16)

- **What the game does now:** in-place reload. Save, then `IngameState.exit()` with the save's mods copied into the "default" list for that one reload. `IngameState.redirectState` is set to `GameLoadingState`, so there is no main menu and no second reload. "Click to start" is pressed for the rider.
- **Timings with 192 mods:**
  - Exit with one mod reload: 2 min 4 s.
  - World load to zone import: 56 s.
  - Zone import to in game: 23 s.
  - Total: about 3 min 24 s. The old route had a second full mod reload and the main menu on top of this.
- **Skipping the Lua reload entirely is unsafe.** Loot distributions merge twice, mod data tables are orphaned, old-world objects stay alive in Lua, and UI singletons go stale.

## Ride screen (plan)

The design preview is `docs/ride-screen-preview.html`: a sprite-stacked bus, zombies to dodge and run over, and the game's look.

**Drawing during `exit()`.** The game presents frames from synchronous code with `Core.StartFrame/EndFrame/StartFrameUI → SpriteRenderer.renderi → EndFrameUI`; its own fades do exactly this. While it draws, `UIManager.useUiFbo` is off.
- **Hook:** draw from the per-file Lua load (`LuaManager.RunLuaInternal`), at most every ~33 ms. Never draw while the game is inside its own frame.
- **Progress:** `LuaManager.loaded.size()`, saved when the ride is armed, is the exact total number of files to reload.

**Drawing during `GameLoadingState`.** An opaque overlay at the end of each frame (`Core.EndFrameUI`).
- **Progress:** `GameLoadingState.gameLoadingString`, plus a counter on `IsoMetaGrid$MetaGridLoaderThread.loadCell` out of the metagrid's cell count.

**Rules:**
- **Fonts:** the game's fonts are destroyed and rebuilt mid-reload, so the screen loads its own `AngelCodeFont` before the ride and keeps it.
- **No Lua or `getText`** during the reload; the screen's strings are set at departure.
- **Game thread only.** Never call GL directly.

## Build order

1. Spike for risk 1.
2. Mount file and `getLotDirectories` patch.
3. Lot offset patch.
4. Reload ride.
5. Destination picker for every installed map.
6. Zone and world map patches.
7. Multiplayer mounts.
