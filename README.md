# Map to Map Bus

A Build 42 mod (id `MapToMapBus`) that runs scheduled buses to any map you have installed and enabled: vanilla Kentucky or any map mod. You keep the same save and the same character. A ride to a map that isn't loaded yet adds it to the running world while the bus drives, so there's no reload and no other mod is loaded again.

**Requires ZombieBuddy.** The map loading, the ride screen and the clock are Java.

## Lines

| Line | Default day shift | Motto |
| --- | --- | --- |
| Slow Hound | +0 | Leave the driving to someone else. |
| Doxson Sprint | +2 | Nonstop, mostly. |
| Megabust | +4 | Fares from one dollar. Seats from none. |
| Trailwaze | +6 | The long way, every way. |

With the defaults, each line calls once every 7 days, starting on day 1 plus its shift. Days are calendar days, and day 0 is the date the game starts. The bus arrives at 09:00 and waits 3 hours. The fare is 10 `Base.Money`. Every value is a sandbox option on the **Map to Map Bus** page, and each line can be switched off there.

## Riding

Every stop gets a **booth**: a ticket kiosk and shelter, built the first time a player comes near. A stop can name its booth's spot (all Kentucky and Springfield stops do, each checked against the map); otherwise the booth goes on the nearest open ground, off the road, with the bus bay on a street and against a curb if there is one. The stop moves to the booth's kerb. While a line's bus is in, that line's bus stands in the bay beside the booth and sounds its horn; it's gone when the window closes. Booth and bus are scenery: they can't be picked up, scrapped or knocked down.

Right-click the booth or the bus: **Bus stop: <name>**. A stop with no room for a booth is served anywhere within its radius (12 tiles by default).

- **While a line's bus is in:** the menu shows **Ride the <line> to <stop>** for each stop that line serves, on every installed map.
- **Otherwise:** it shows the day and hour of the next bus.

A ride shows the ride screen for at least 30 seconds (sandbox **Shortest ride**): a bus on a Kentucky road, a sky that time-lapses through the trip, and a progress bar. While it's up, the rider is a ghost and can't be hurt. If the destination map isn't loaded, it's added while the bus drives. On arrival:
- the rider is placed on open ground at the stop,
- the clock moves forward by the trip (the real distance at the bus speed, 70 km/h by default, plus half an hour),
- the rider takes the hunger, thirst, tiredness and boredom of those hours.

## Stops

- **Vanilla Kentucky:** 11 towns are built in (`Stops/Vanilla_Kentucky.lua`), each with its real latitude and longitude.
- **Maps that add their own stops:** a map registers them from its own mod, in shared Lua. Guard the call so it does nothing when the bus mod is off:

```lua
local mods = getActivatedMods()
if not (mods:contains("MapToMapBus") or mods:contains("\\MapToMapBus")) then return end
require "MapToMapBus/MapToMapBus_Core"
MapToMapBus.addStop{
  id = "mytown_depot", name = "My Town - Depot",
  map = "My Map Folder",              -- folder under media/maps
  x = 12345, y = 6789, z = 0,         -- riders land on open ground near here
  lines = { "SlowHound", "Trailwaze" },
  lat = 37.21, lon = -93.29,          -- optional: real place, for the trip's length
  booth = { x = 12344, y = 6788, f = "S" },  -- optional: the booth's north-west square, facing S or E
}
```

  A mod can also add a line with `MapToMapBus.addLine{ id, name, motto, offset }`. You switch it off with a sandbox boolean named after its `id`.
- **Every other map:** it gets a stop at each of its spawn regions, the towns the new-game screen offers. They are read from `spawnregions.lua`, or from a town folder's `spawnpoints.lua`. A map with no spawn data gets one stop at its `map.info` centre. **Stops for every map** turns this off.

## Limits

- **Overlapping maps:** a map whose cells overlap a loaded map can't be added; the stop says so.
- **Single player:** adding maps is single player only.
- **The world grid:** it is sized at load to fit every enabled map (one-time; the explored world map is kept). A map enabled after a save was last loaded needs one load of that save before the bus can reach it.

## Project layout

| Path | What it is |
| --- | --- |
| `MapToMapBus/` | The mod folder, as it goes into `Zomboid/mods` or a Workshop item's `Contents/mods` |
| `java/src/maptomapbus/` | The Java side: live mount, ride screen, clock, grid bounds, explored-map fix, zone import |
| `java/test/` | `RenderPreview` renders a ride-screen frame to a PNG, no game needed |
| `docs/DESIGN.md` | How it works, why, and the in-game test results |
| `docs/ride-screen-preview.html` | Browser preview of the ride screen |
| `tests/test_map_to_map_bus.py` | Mock-runtime Lua tests (needs `pip install lupa`) |
| `tools/build_java.py` | Builds the jar. Refuses one whose hook code calls anything non-public |
| `tools/make_tiles.py` | Draws the booth and parked-bus tiles and writes the tile pack (`docs/tiles-preview.png`) |
| `tools/review_stops.py` | Reads a map's cells around each stop and finds booth spots off the road with the bay on the street; draws `docs/stops/<id>.png` (dev tool, needs KnoxMap's `knoxlots.exe`) |
| `tests/test_booths.py` | Booth placement and the parked bus, against a mock world |
| `tools/install.py` | Copies the mod into `~/Zomboid/mods/MapToMapBus` (`--dest` elsewhere, `--check` lists drift, `--prune` removes leftovers) |

Ahmi Pixel, the ride screen's font, is by Ahmi Darrow under the SIL Open Font License 1.1 (`MapToMapBus/42/media/MapToMapBus/AhmiPixel/`).
