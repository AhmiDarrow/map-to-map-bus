# Map to Map Bus

A Build 42 mod (id `MapToMapBus`) that runs scheduled buses to any map you have installed and enabled: vanilla Kentucky or any map mod. You keep the same save and the same character. A ride to a map that isn't loaded yet adds it to the running world while the bus drives, so there's no reload and no other mod is loaded again.

**Requires ZombieBuddy.** The map loading, the ride screen and the clock are Java.

## Lines

Each map has one **hub** (Kentucky: Louisville; Springfield: Park Central Square). Every bus has its own kind of route:

| Line | Route | Default day shift | Motto |
| --- | --- | --- | --- |
| Doxson Sprint | Express: hub to hub, between maps | +2 | Nonstop, mostly. |
| Slow Hound | Local: half of a map's towns and its hub | +0 | Leave the driving to someone else. |
| Trailwaze | Local: the other half of a map's towns and its hub | +6 | The long way, every way. |
| Megabust | Cheap link: one town per map to the other maps' link towns | +4 | Fares from one dollar. Seats from none. |

So to cross from Riverside, KY to Nixa, MO you take the Trailwaze to Louisville, the Doxson Sprint to the Square, then the Trailwaze to Nixa; or the Slow Hound to Muldraugh and the Megabust to Battlefield. **Local lines** (sandbox) switches off rides within a map.

With the defaults, each line calls once every 7 days, starting on day 1 plus its shift. Days are calendar days, and day 0 is the date the game starts. The bus arrives at 09:00 and waits 3 hours. Fares are in `Base.Money`: Slow Hound and Trailwaze 10, Doxson Sprint 25, Megabust 3. Every value is a sandbox option (below), and each line can be switched off.

## Options

Every option is on the **Map to Map Bus** page of the sandbox settings (generated from `sandbox-options.txt`).

| Option | Key | Default (range) | What it does |
| --- | --- | --- | --- |
| Buses running | `Enabled` | on | Off, no bus calls at any stop. |
| Days between buses | `IntervalDays` | 7 (1–90) | Each line calls once every this many days. 7 is once a week. |
| First bus day | `FirstDay` | 1 (0–365) | Day of the first bus, counted in calendar days. Day 0 is the date the game starts. |
| Arrival hour | `ArrivalHour` | 9 (0–23) | Hour of the day (0-23) the bus pulls in. |
| Hours at the stop | `WaitHours` | 3 (1–24) | How long the bus waits before it leaves without you. |
| Ride length without coordinates (hours) | `TravelHours` | 6 (0–48) | Used when the stops don't say where they are in the real world. Otherwise the ride takes the real distance at the bus speed. The clock moves forward by the ride. |
| Fare item | `FareItem` | Base.Money | Full item type the driver takes, for example Base.Money. |
| Fare amount | `FareCount` | 10 (0–1000) | The fare on lines added by other mods (the four built-in lines have their own fare options). |
| Local lines | `LocalLines` | on | On, the local lines (Slow Hound, Trailwaze) run between a map's towns and its hub. Off, buses only go to other maps: Doxson Sprint hub to hub, Megabust from its link towns. |
| Stop size (tiles) | `StopRadius` | 12 (2–50) | How close to a stop you must stand to catch the bus. |
| Slow Hound line | `SlowHound` | on | Off, this line never calls; its stops show it as not running. |
| Slow Hound day shift | `SlowHoundOffset` | 0 (0–89) | Days after the first bus day this line starts calling. |
| Slow Hound: fare | `SlowHoundFare` | 10 (0–1000) | How many of the fare item a Slow Hound ride costs. 0 rides free. |
| Doxson Sprint line | `DoxsonSprint` | on | Off, this line never calls; its stops show it as not running. |
| Doxson Sprint day shift | `DoxsonSprintOffset` | 2 (0–89) | Days after the first bus day this line starts calling. |
| Doxson Sprint: fare | `DoxsonSprintFare` | 25 (0–1000) | How many of the fare item a Doxson Sprint ride costs. 0 rides free. |
| Megabust line | `Megabust` | on | Off, this line never calls; its stops show it as not running. |
| Megabust day shift | `MegabustOffset` | 4 (0–89) | Days after the first bus day this line starts calling. |
| Megabust: fare | `MegabustFare` | 3 (0–1000) | How many of the fare item a Megabust ride costs. 0 rides free. |
| Trailwaze line | `Trailwaze` | on | Off, this line never calls; its stops show it as not running. |
| Trailwaze day shift | `TrailwazeOffset` | 6 (0–89) | Days after the first bus day this line starts calling. |
| Trailwaze: fare | `TrailwazeFare` | 10 (0–1000) | How many of the fare item a Trailwaze ride costs. 0 rides free. |
| Stops for every map | `AutoStops` | on | A map with no bus stops of its own gets one at each of its spawn locations (the towns the new-game screen offers), or one at its centre if it has none. |
| Bus speed (km/h) | `BusSpeed` | 70 (10–200) | Average speed, stops included. The ride takes the real distance between stops at this speed, and the clock moves forward by that much. |
| Shortest ride (seconds) | `MinRideSeconds` | 30 (0–300) | The ride screen stays up at least this long, however fast the new map loads. |
| Arrival grace (seconds) | `ArrivalGraceSeconds` | 10 (0–60) | After a ride, zombies don't notice the rider and nothing can hurt them for this long, to get their bearings at the new stop. 0 turns it off. |
| Time at stops (hours) | `StopHours` | 0.5 (0–12) | Added to every trip's driving time (distance at the bus speed) for stops along the way. |
| Rides take time | `AdvanceClock` | on | On, the clock moves forward by the trip's length when you arrive. Off, you arrive at the hour you left. |
| Ride toll (%) | `RideToll` | 100 (0–300) | How much hunger, thirst, tiredness and boredom the hours on the bus cost you. 100 is an ordinary day's rate, 0 none. |
| Bus stop booths | `Booths` | on | Builds a ticket booth at each stop the first time a player comes near. Off, stops are served within their radius. Booths already built stay. |
| Booth search (tiles) | `BoothSearchTiles` | 40 (8–80) | How far from a stop's point a booth may go, for stops with no booth spot of their own. |
| Bus parks at the stop | `ParkedBus` | on | While a line's bus is in, it stands beside the booth. |
| Bus horn | `BusHorn` | on | The bus sounds its horn when it pulls in. |
| Horn draws zombies (tiles) | `HornZombieRadius` | 30 (0–150) | How far away zombies hear the horn. 0: they don't. |
| Say when the bus is in | `Announce` | on | A message over your head when a bus pulls in at the stop you're at. |
| Bus news | `BusNews` | on | When a line's bus pulls in, every player is told, wherever they are (on a server, everyone online). |

## Riding

Every stop gets a **booth**: a ticket kiosk and shelter, built the first time a player comes near. A stop can name its booth's spot (all Kentucky and Springfield stops do, each checked against the map); otherwise the booth goes on the nearest open ground, off the road, with the bus bay on a street and against a curb if there is one. The stop moves to the booth's kerb. While a line's bus is in, that line's bus stands in the bay beside the booth and sounds its horn; it's gone when the window closes. Booth and bus are scenery: they can't be picked up, scrapped or knocked down.

Right-click the booth or the bus: **Bus stop: <name>**. A stop with no room for a booth is served anywhere within its radius (12 tiles by default).

- **While a line's bus is in:** the menu shows **Ride the <line> to <stop>** for each stop on that line's route, on every installed map. Each ride's tooltip says what it is: the line's route, the fare, the distance and hours on the road, when it gets in, and the arrival grace. Each ride's tooltip says what it is: the line's route, the fare, the distance and hours on the road, when it gets in, and the arrival grace. Each ride's tooltip says what it is: the line's route, the fare, the distance and hours on the road, when it gets in, and the arrival grace.
- **Otherwise:** it shows the day and hour of the next bus.
- **Timetable** (top of the menu) opens a window: the lines calling at this stop, where each goes from here, fares and next buses; every line's whole route; and the latest bus news.

**Bus news:** when a line's bus pulls in, every player is told (on a server, everyone online), once per visit. Sandbox **Bus news** turns it off.

A ride shows the ride screen for at least 30 seconds (sandbox **Shortest ride**): a bus on a Kentucky road, a sky that time-lapses through the trip, and a progress bar. While it's up, the rider is a ghost and can't be hurt. If the destination map isn't loaded, it's added while the bus drives. On arrival:
- the rider is placed on open ground at the stop,
- the clock moves forward by the trip (the real distance at the bus speed, 70 km/h by default, plus time at stops, half an hour by default),
- the rider takes the hunger, thirst, tiredness and boredom of those hours (sandbox Ride toll),
- for 10 seconds (sandbox Arrival grace) zombies don't notice the rider and nothing can hurt them.

## Stops

- **Vanilla Kentucky:** 12 towns are built in (`Stops/Vanilla_Kentucky.lua`), Louisville the hub, each with its real latitude and longitude.
- **Maps that add their own stops:** a map registers them from its own mod, in shared Lua. Guard the call so it does nothing when the bus mod is off:

```lua
local mods = getActivatedMods()
if not (mods:contains("MapToMapBus") or mods:contains("\\MapToMapBus")) then return end
require "MapToMapBus/MapToMapBus_Core"
MapToMapBus.addStop{
  id = "mytown_depot", name = "My Town - Depot",
  map = "My Map Folder",              -- folder under media/maps
  x = 12345, y = 6789, z = 0,         -- riders land on open ground near here
  lines = { "SlowHound" },             -- local and link lines calling here (the express needs no listing)
  hub = true,                         -- one stop per map: where the express calls; list both local lines on it
  lat = 37.21, lon = -93.29,          -- optional: real place, for the trip's length
  booth = { x = 12344, y = 6788, f = "S" },  -- optional: the booth's north-west square, facing S or E
}
```

  A mod can also add a line with `MapToMapBus.addLine{ id, name, motto, offset, kind }`; `kind` is `"local"`, `"link"`, `"express"` or (the default) `"any"`, which runs between maps from every stop listing it. You switch it off with a sandbox boolean named after its `id`.
- **Every other map:** it gets a stop at each of its spawn regions, the towns the new-game screen offers. They are read from `spawnregions.lua`, or from a town folder's `spawnpoints.lua`. The town with the most spawn points is the hub; the others take the two local lines in turn, and the biggest of them is the Megabust link. A map with no spawn data gets one stop at its `map.info` centre. **Stops for every map** turns this off.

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
