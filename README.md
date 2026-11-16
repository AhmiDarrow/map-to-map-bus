# Map to Map Bus

Build 42 mod (id `MapToMapBus`). Buses run on a timetable between the maps loaded in your world. You keep the same save and the same character. It works with any map, and it doesn't need to know a map by name. It is a standalone mod. Map projects such as Springfield, MO can ship it in their Workshop item and register their own stops.

## Lines

| Line | Default day shift | Motto |
| --- | --- | --- |
| Slow Hound | +0 | Leave the driving to someone else. |
| Doxson Sprint | +2 | Nonstop, mostly. |
| Megabust | +4 | Fares from one dollar. Seats from none. |
| Trailwaze | +6 | The long way, every way. |

With the defaults, each line calls once every 7 days and starts on day 1 plus its shift. The bus arrives at 09:00 and waits 3 hours. The fare is 10 `Base.Money`. Every value is a sandbox option on the **Map to Map Bus** page, and each line can be switched off there.

## Riding

Stand within the stop radius (12 tiles by default) and right-click: **Bus stop: <name>**.

- When a line's bus is in, you see **Ride the <line> to <stop>** for every stop that line serves in this world.
- When it isn't, the menu shows the day and hour of the next bus.

During the ride the screen fades to black. The driver takes the fare, and you get off on the nearest open ground at the destination. A ride also costs the hunger, thirst, tiredness and boredom of the ride length. The clock does not move.

## The one rule: same world

A save loads one world: the map you picked on the new-game screen, plus every map that adds itself to it with `lots=`. A bus can only go to stops whose map folder is in that world (`getLotDirectories()`), and stops for maps you didn't load are hidden. To ride between two maps, they have to be loaded into one world without overlapping cells.

## Stops

- **Vanilla Kentucky:** 11 towns are built in (`Stops/Vanilla_Kentucky.lua`).
- **Maps with compatibility:** a map registers its own stops from shared Lua in its own mod. Guard the call so the file does nothing when the bus mod is off:

```lua
local mods = getActivatedMods()
if not (mods:contains("MapToMapBus") or mods:contains("\\MapToMapBus")) then return end
require "MapToMapBus/MapToMapBus_Core"
MapToMapBus.addStop{
  id = "mytown_depot", name = "My Town - Depot",
  map = "My Map Folder",            -- folder under media/maps
  x = 12345, y = 6789, z = 0,       -- riders land on open ground near here
  lines = { "SlowHound", "Trailwaze" },
}
```

  A mod can also add its own line with `MapToMapBus.addLine{ id, name, motto, offset }`. You switch it off with a sandbox boolean named after its `id`.
- **Every other map:** it gets one automatic stop at the center point in its `map.info` (`zoomX`/`zoomY`), served by all lines. The sandbox option **Stops for every map** turns this off. A map that registers its own stops gets no automatic stop.

## Status

- Version 0.1.0.
- Not yet tested in game. The timetable, map filtering, automatic stops and ticket office pass `tests/test_map_to_map_bus.py`.
- Riding to maps outside the save's world is being designed and tested: see [docs/DESIGN.md](docs/DESIGN.md).
- Multiplayer: the server checks the timetable and takes the fare, but the teleport runs on the client, and that is untested on a server.
- There is no bus vehicle at the stop yet.

## Project layout

| Path | What it is |
| --- | --- |
| `MapToMapBus/` | The mod folder, as it goes into `Zomboid/mods` or a Workshop item's `Contents/mods` |
| `docs/DESIGN.md` | How rides to maps outside the save's world work, and test results |
| `tests/test_map_to_map_bus.py` | Mock-runtime Lua tests (needs `pip install lupa`) |
| `tools/install.py` | Copies the mod into `~/Zomboid/mods/MapToMapBus`; `--dest` installs it elsewhere, `--check` lists drift |
