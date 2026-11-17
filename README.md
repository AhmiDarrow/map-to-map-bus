# Map to Map Bus

![The ride screen at dusk: a Megabust bus on a Kentucky road, zombies along the verge](docs/img/ride-dusk.png)

A Project Zomboid Build 42 mod (id `MapToMapBus`) that runs scheduled buses between towns and to **any map you have installed and enabled**: vanilla Kentucky or any map mod. You keep the same save and the same character. A ride to a map that isn't loaded yet adds it to the running world while the bus drives, so there's no reload and no other mod is loaded again.

**Requires ZombieBuddy.** The map loading, the ride screen and the clock are Java.

## In short

1. Every town's bus stop gets a **booth**: a ticket kiosk and shelter, on the roadside.
2. Each of the four **lines** calls on its own day of the week (all sandbox options), and its bus parks beside the booth while it waits.
3. Right-click the booth or the bus, read the **timetable**, pick a ride and pay the fare.
4. The **ride screen** plays for at least 30 seconds while the destination loads. You step off at the other booth; the clock has moved on by the trip's length; and for 10 seconds the dead haven't noticed you yet.

## The booth and the bus

![The booth in both facings and the four buses](docs/booth-and-bus.png)

The booth and the parked bus are drawn for the mod (`tools/make_tiles.py`) in the game's own isometric style. The bus is the ride screen's bus at about half the size of a real one. It shows years on the road after the end of the world: boarded and plated windows, mesh, rust, bullet holes, luggage on the roof, a welded ram, and a passenger roped to the front.

![The front of the bus: the ram and the zombie roped to it](docs/bus-front-zoom.png)

- **Building it:** a booth is built the first time a player comes near a stop. Stops can name their booth's spot; all Kentucky and Springfield stops do, each checked against the map (below). Other stops get the nearest open ground: the booth and kerb stay off the road, and the bus bay goes on a street, against a curb if there is one.
- **What it can't do:** nothing can pick it up, scrap it or knock it down.
- **The bus:** while a line's bus is in, it stands in the bay beside the booth and sounds its horn, which nearby zombies hear too. It's gone when the bus leaves.
- **Parked cars:** the bay is cleared of wrecks the map left there, never of a car anyone has used. A booth waits for your car to move.

![All four liveries, both facings](docs/tiles-preview.png)

## Routes

![Route map: Kentucky and Springfield, their hubs, local lines and the links between them](docs/img/routes.png)

Each map has one **hub**: in Kentucky, Louisville; in Springfield, Park Central Square. Every bus has its own kind of route:

| Line | Route | Calls | Fare | Motto |
| --- | --- | --- | --- | --- |
| **Doxson Sprint** | Express: hub to hub, between maps | day 3, then weekly | 25 | Nonstop, mostly. |
| **Slow Hound** | Local: half of a map's towns and its hub | day 1, then weekly | 10 | Leave the driving to someone else. |
| **Trailwaze** | Local: the other half and the hub | day 7, then weekly | 10 | The long way, every way. |
| **Megabust** | Cheap link: one town per map to the other maps' link towns | day 5, then weekly | 3 | Fares from one dollar. Seats from none. |

For example, to get from Riverside, KY to Nixa, MO:
- **Through the hubs:** the Trailwaze to Louisville, the Doxson Sprint to the Square, then the Trailwaze to Nixa.
- **The cheap way:** the Slow Hound to Muldraugh, then the Megabust to Battlefield.

Buses arrive at 09:00 and wait 3 hours. Days are calendar days; day 0 is the date the game starts. Fares are `Base.Money`. Every number here is a sandbox option ([Options](#options)), and each line can be switched off.

## Riding

Right-click the booth or the bus: **Bus stop: <name>**.

- **Timetable** opens a window with:
  - the lines calling here, with each one's route, next bus, how often it runs, fare, and where it goes from this stop (stops on other maps are marked)
  - every line's whole route
  - the latest bus news
- **While a line's bus is in:** **Ride the <line> to <stop>**, one entry for each stop on its route. Each ride's tooltip says:
  - the route and the fare
  - the distance and the hours on the road
  - when it gets in, e.g. "about 19:40 the next day"
  - how long you'll go unnoticed after you step off
- **Otherwise:** the day and hour of each line's next bus.

**Bus news:** when a line's bus pulls in, every player is told, wherever they are; on a server, that's everyone online.

### The ride

| Day | Night |
| --- | --- |
| ![Ride screen by day](docs/img/ride-day.png) | ![Ride screen at night](docs/img/ride-night.png) |

The ride screen stays up for at least 30 seconds, however fast the map loads. A pixel bus drives a Kentucky road, dodging zombies and running some over. The sky starts at the hour you left and time-lapses through the trip, and a progress bar follows the map loading. While it's up, the rider is a ghost and can't be hurt.

On arrival:
- **Where you land:** on the booth's kerb at the destination.
- **The clock:** it moves forward by the trip. That's the real distance between the towns at 70 km/h, plus half an hour at stops.
- **You:** you take the hunger, thirst, tiredness and boredom of those hours.
- **Arrival grace:** for 10 seconds zombies don't notice you and nothing can hurt you, enough to get your bearings.

## Stops

- **Vanilla Kentucky:** 12 towns are built in (`Stops/Vanilla_Kentucky.lua`), with Louisville as the hub. Each town's stop is in its commercial centre, found from the map's own shops and streets, and each has its real latitude and longitude.
- **Springfield, Missouri:** ships its own 8 stops (in the Springfield mod), with the Square as the hub.

Every booth spot was checked against the map files with `tools/review_stops.py`. In these maps:
- **Booth (red) and kerb (white):** on a sidewalk or open ground, never in the road.
- **Bus bay (blue):** on the street.
- **Map colours:** grey is road, light grey is sidewalk, red-brown is shops, brown is homes.

| Kentucky | |
| --- | --- |
| ![Kentucky stops, 1 of 2](docs/stops/kentucky-a.png) | ![Kentucky stops, 2 of 2](docs/stops/kentucky-b.png) |

![Springfield stops](docs/stops/springfield.png)

### Adding stops to your map

A map registers its stops from its own mod, in shared Lua. Guard the call so it does nothing when the bus mod is off:

```lua
local mods = getActivatedMods()
if not (mods:contains("MapToMapBus") or mods:contains("\\MapToMapBus")) then return end
require "MapToMapBus/MapToMapBus_Core"
MapToMapBus.addStop{
  id = "mytown_depot", name = "My Town - Depot",
  map = "My Map Folder",              -- folder under media/maps
  x = 12345, y = 6789, z = 0,         -- riders land on open ground near here
  lines = { "SlowHound" },            -- local and link lines calling here (the express needs no listing)
  hub = true,                         -- one stop per map: where the express calls; list both local lines on it
  lat = 37.21, lon = -93.29,          -- optional: the real place, for the trip's length
  booth = { x = 12344, y = 6788, f = "S" },  -- optional: the booth's north-west square, facing S or E
}
```

A mod can also add a line with `MapToMapBus.addLine{ id, name, motto, offset, kind }`:
- **`kind`:** `"local"`, `"link"`, `"express"`, or `"any"` (the default), which runs between maps from every stop that lists it.
- **Switching it off:** use the sandbox boolean named after its `id`.
- **Its fare:** `<id>Fare` if that option exists, otherwise **Fare amount**.

### Every other map

Without stops of its own, a map gets one at each of its spawn regions: the towns the new-game screen offers, read from `spawnregions.lua` or a town folder's `spawnpoints.lua`.
- **The hub:** the town with the most spawn points.
- **Local lines:** the other towns take the two local lines in turn.
- **The Megabust link:** the biggest of the other towns.
- **No spawn data:** one stop at the `map.info` centre.

**Stops for every map** turns this off.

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
| Local lines | `LocalLines` | on | On, the local lines (Slow Hound, Trailwaze) run between the stops on their route within a map, the hub among them. Off, buses only go to other maps: Doxson Sprint hub to hub, Megabust from its link towns. |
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

## Multiplayer

- **The ticket office is the server:** it checks the timetable, takes the fare, issues a ticket, and gives the fare back if a ride fails. One open ticket per rider.
- **Booths and buses:** they live in the server's save and are sent to players when they change.
- **Adding a map mid-game:** single player only. On a server, the admin enables the maps.

## Limits

- **Overlapping maps:** a map whose cells overlap a loaded map can't be added; the stop says so.
- **The world grid:** it's sized at load to fit every enabled map. This is one-time, and the explored world map is kept. A map enabled after a save was last loaded needs one load of that save before the bus can reach it.

## How fast is it

Measured adding Springfield (7,425 cells, about 149,000 buildings, about 188,000 zones) to a Kentucky save:

- **Off the game thread, while the bus drives:**
  - parsing the map's cells
  - reading its 17 MB `objects.lua`
  - indexing its rooms
  - handing zombie density to the game
- **On the game thread when the bus gets in:** about **1.7 s** in the measured run, down from 2.8 s. Zones went from 1.8 s to 0.47 s. Room indexing has since moved off the game thread too, but that build hasn't been timed yet.

Details are in [`docs/DESIGN.md`](docs/DESIGN.md).

## Project layout

| Path | What it is |
| --- | --- |
| `MapToMapBus/` | The mod folder, as it goes into `Zomboid/mods` or a Workshop item's `Contents/mods` |
| `java/src/maptomapbus/` | The Java side: live mount, zone reader and import, ride screen, clock, grid bounds, explored-map fix |
| `java/test/` | `RenderPreview` renders a ride-screen frame to a PNG; `ZoneFileCheck` times the zone reader on a map. No game needed |
| `docs/DESIGN.md` | How it works, why, and the in-game test results |
| `docs/ride-screen-preview.html` | Browser preview of the ride screen |
| `tests/test_map_to_map_bus.py` | Mock-runtime Lua tests: timetable, routes, tickets, zones, options, news, timetable window (needs `pip install lupa`) |
| `tests/test_booths.py` | Booth placement and the parked bus, against a mock world |
| `tools/build_java.py` | Builds the jar. Refuses one whose hook code calls anything non-public |
| `tools/make_tiles.py` | Draws the booth and bus tiles and writes the tile pack (`docs/tiles-preview.png`) |
| `tools/review_stops.py` | Reads a map's cells around each stop and finds booth spots off the road with the bay on the street; draws `docs/stops/<id>.png` (dev tool, needs KnoxMap's `knoxlots.exe`) |
| `tools/draw_routes.py` | Draws the route map (`docs/img/routes.png`) from the stop lists |
| `tools/install.py` | Copies the mod into `~/Zomboid/mods/MapToMapBus` (`--dest` elsewhere, `--check` lists drift, `--prune` removes leftovers) |

Ahmi Pixel, the ride screen's font, is by Ahmi Darrow under the SIL Open Font License 1.1 (`MapToMapBus/42/media/MapToMapBus/AhmiPixel/`).
