# Map to Map Bus

![The ride screen at dusk: the bus on a Kentucky road, blood on its nose, zombies along the verge and burning wrecks behind](docs/img/ride-dusk.png)

Scheduled buses that carry your Project Zomboid character to any installed map, in the same save.

A Build 42 mod (id `MapToMapBus`). Buses run between towns and to any map you have installed and enabled: vanilla Kentucky or a map mod. You keep the same character. A ride to a map that isn't loaded yet adds it to the running world while the bus drives, so there's no reload and no other mod is loaded again.

**Steam Workshop:** [Map to Map Bus](https://steamcommunity.com/sharedfiles/filedetails/?id=3848342684)

**Requires [ZombieBuddy](https://steamcommunity.com/sharedfiles/filedetails/?id=3619862853)** (2.3.0 or newer) and Project Zomboid 42.22 or newer. Approve `MapToMapBus.jar` when the game asks. The map loading, the ride screen and the clock are Java.

**Translated** into every language Project Zomboid ships (29, from Arabic to Ukrainian): menus, timetables, messages, tooltips and every sandbox option. Stop, line and map names stay as they are. The ride screen's pixel font draws Latin letters only, so in Russian, Ukrainian, Chinese, Japanese, Korean and Thai its lettering stays in English. `tests/test_translations.py` checks every language against English: same keys, same placeholders, UTF-8 without BOM.

## Install

**Workshop.** Subscribe to [Map to Map Bus](https://steamcommunity.com/sharedfiles/filedetails/?id=3848342684) and to [ZombieBuddy](https://steamcommunity.com/sharedfiles/filedetails/?id=3619862853). In the main menu, Mods, enable both, then start or continue a save. Enable the map mods you want to visit.

**From this folder.** Copy `MapToMapBus` to `%USERPROFILE%\Zomboid\mods\MapToMapBus` on Windows or `~/Zomboid/mods/MapToMapBus` on Linux and macOS. The folder includes `MapToMapBus.jar`. With the game closed, `python tools/install.py` copies it to the default location. Use `--dest` for a different folder and `--check` to list differences. Enable both mods the same way.

On a dedicated server, install this mod and ZombieBuddy on the server and on every player, Java included. List every map you want to travel between in the server's `Map=` line before the world starts. The mod does not add a map mid-game on a server. In single player it does, during the ride.

For a manual Springfield installation on a Windows dedicated server, put the mod in a regular directory. Build 42.22.2 can fail to resolve Springfield's animation files during its checksum when the mod folder is an NTFS junction.

## In short

1. Kentucky has **19 roadside stops**, including seven neighborhood stops. Hover over a gold marker on the world map for the stop name, or right-click it to open its timetable.
2. All four lines run daily from the first in-game day by default. Board any time from **06:00 to midnight** at a stop the line serves.
3. Right-click the booth or the bus, read the **timetable**, pick a ride and pay the fare.
4. The **ride screen** plays for at least 60 seconds while the destination loads, and holds until its booth and bus are in. You step off at the other booth (in single player the clock has moved on by the trip's length), and the bus honks that it's in, which draws the dead: for 10 seconds (Arrival grace) they haven't noticed you yet.

## The booth and the bus

![The booth in both facings and the four buses](docs/booth-and-bus.png)

The booth is drawn for the mod (`tools/make_tiles.py`) in the game's own isometric style. The parked bus is a 3D vehicle (`tools/make_bus_model.py`): beaten up, with boarded and plated windows, mesh, rust, bullet holes, luggage on the roof and a welded ram. It's a prop: nobody can get in, drive it, loot it or tow it.

Every bus carries a trophy on its ram: a dead zombie built from the game's own body and skins, a different one for each line, hung on spikes and bound with barbed wire.

- **Building it:** a booth is built the moment its stop's ground first loads, and is saved with the world from then on. Only the bus comes and goes. Stops can name their booth's spot; all of vanilla Kentucky's do, each checked against the map. Other stops get the nearest open ground: the booth and kerb stay off the road, and the bus bay goes on a street, against a curb if there is one.
- **What it can't do:** nothing can pick it up, scrap it or knock it down.
- **The bus:** while a line's bus is in, it stands in the bay beside the booth and gives a short "beep beep" on its horn, which nearby zombies hear too. It's gone when the bus leaves.
- **Parked cars:** the bay is cleared of wrecks the map left there, never of a car anyone has used. A booth waits for your car to move.

## Routes

Each map has one **hub**: in vanilla Kentucky, Louisville. A map mod names its own hub, or gets one automatically. Every bus has its own kind of route:

| Line | Route | Calls | Fare (base + per mile) | Motto |
| --- | --- | --- | --- | --- |
| **Doxson Sprint** | Express: hub to hub, between maps | every day | $20 + 13¢ | Nonstop, mostly. |
| **Slow Hound** | Local: half of a map's towns and its hub | every day | $2 + 40¢ | Leave the driving to someone else. |
| **Trailwaze** | Local: the other half and the hub | every day | $3 + 40¢ | The long way, every way. |
| **Megabust** | Cheap link: one town per map to the other maps' link towns | every day | $10 + 6¢ | Fares from ten dollars. Seats from none. |

For example, to get from Riverside, KY to a town on another map:
- **Through the hubs:** the Trailwaze to Louisville, the Doxson Sprint to the other map's hub, then that map's local line to the town.
- **The cheap way:** the Slow Hound to Muldraugh, then the Megabust to the other map's link town.

Buses board from 06:00 to midnight by default. The optional dawn-to-dusk schedule follows seasonal daylight. Day 0 is the calendar date the game starts. Fares go by distance: a base fare plus so much a mile, so a ride across a map costs a few dollars and a ride to another map several times that (Muldraugh, KY to a map 400 miles away: about $34 on the Megabust, $72 on the Doxson Sprint). Zombies carry about 50¢ each in their wallets; a $100 money bundle pays too, and the driver gives change in bills. Fares are `Base.Money`. Every number here is a sandbox option ([Options](#options)), and each line can be switched off.

## Riding

Right-click the booth or the bus, or press the interact key beside it: **Bus stop: <name>**.

- **Timetable** opens a window with:
  - the lines calling here, with each one's route, next bus, how often it runs, fare, and where it goes from this stop (stops on other maps are marked)
  - every line's whole route
  - the latest bus news
- **While a line's bus is in:** **<line> to <stop> (fare)**, one entry for each stop on its route, with that ride's own price. Each ride's tooltip says:
  - the route and the fare
  - the distance in miles
  - in single player, when it gets in, e.g. "about 19:40 the next day"
  - how long you'll go unnoticed after you step off
- **Otherwise:** the day and hour of each line's next bus.

**Bus news:** when a line's bus pulls in, every player is told, wherever they are; on a server, that's everyone online.

### The ride

<p>
<img src="docs/img/ride-night-rain.png" width="32%" alt="A rainy night: headlights on, the cabin lit, zombies on the road">
<img src="docs/img/ride-snow.png" width="32%" alt="Snow falling on the ride, smoke over the city">
<img src="docs/img/ride-day.png" width="32%" alt="By day: a zombie dragged along the side of the bus, blood on the road">
</p>

The ride screen stays up for at least 60 seconds, however fast the map loads. A pixel bus drives a Kentucky road, its wheels turning and its body leaning into lane changes. The driver looks ahead and swerves round zombies in the road, or runs them down: a zombie is either hit or passed with a clear gap, never through the bus. Some grab on and are dragged along the side until they fall off. Blood sprays differently on every hit, lands on the road and streaks down the bus, dripping off as it rides (rain washes it away faster). Now and then, about one ride in six, you pass someone by the road being pulled down by a pack of them. The status line counts down the miles to go, and a progress bar follows the map loading.

- **The sky and weather:** in single player the sky starts at the hour you left and time-lapses through the trip. On a server, where the clock doesn't move for a ride, it shows the game's own time as it goes by. Rain and snow follow the game's weather.
- **Smooth on a busy game:** the scene is drawn on its own thread at a steady 60 frames a second, so the game hitching while it loads the destination doesn't stutter the animation. While it's up, the rider is a ghost and can't be hurt. Their body waits too, from boarding until they're off the bus: wounds don't bleed or heal and infection doesn't grow, so a bleeding rider arrives bleeding, not dead (or healed).

On arrival:
- **Where you land:** on the booth's kerb at the destination. You're moved there as soon as the ride starts, hidden and safe behind the ride screen, so the stop's ground loads during the ride; its booth and bus go up as it comes in. If they aren't in when the shortest ride is over, the screen holds ("securing the stop") for up to 30 seconds more.
- **The clock (single player):** it moves forward by the trip. That's the real distance between the towns at 45 mph, plus half an hour at stops.
- **You:** you take the hunger, thirst, tiredness and boredom of those hours (on a server too, though the clock doesn't move). Your body waits on the bus: wounds don't bleed or heal.
- **Sharing the bus (servers):** when other players are online, a paid bus waits 2 minutes at the stop for more passengers. You sit aboard behind the ride screen, the bus standing at the stop and a countdown showing, safe from everything; press Interact to get off and get your fare back. If the last rider gets off (or leaves the game), the countdown is off and the bus simply carries on its normal day at the stop. Others see "leaves in 1:30 (1 aboard)" in the stop menu and can still get on, even after the line's window closes. Everyone aboard leaves together, each for their own stop. Alone on the server it leaves at once. An option.
- **Arrival grace:** the bus honks that it has arrived, which draws zombies; for 10 seconds they don't notice you and nothing can hurt you. Zombies right at the stop (within 8 tiles) are cleared away in the first 10 seconds, as if the bus scattered them, and the rest within 18 tiles stand idle, so even a crowded city stop can't pin you. The bus honks only as the ride screen lifts, never while you're still behind it. All of it is options.

## Stops

- **Vanilla Kentucky:** 19 built-in stops, with downtown Louisville as the express hub.
- **Springfield, Missouri:** Both local lines serve seven city stops: Park Central Square, Commercial Street, Ozark Empire Fairgrounds, Westport Park, Evangel University, Mass Bro Shop, and Batterfield Mall. The metro network also serves Battlefield, Nixa, Ozark, Republic, Rogersville, Strafford, and Willard. Doxson Sprint serves Park Central Square, and Megabust serves Battlefield.
- **Other maps:** authors can register stops in shared Lua. Maps without assigned stops get them automatically.

Kentucky's booth spots were checked against the map files with `tools/review_stops.py`: booth and kerb on a sidewalk or open ground, never in the road; the bus bay on the street. Its pictures of each stop are in `docs/stops/`.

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

A mod can also add a line with `MapToMapBus.addLine{ id, name, motto, offset, kind, fare, farePerMile }`:
- **`kind`:** `"local"`, `"link"`, `"express"`, or `"any"` (the default), which runs between maps from every stop that lists it.
- **Switching it off:** use the sandbox boolean named after its `id`.
- **Its fare:** `<id>Fare` and `<id>FarePerMile` if those options exist, otherwise `fare` and `farePerMile` in its `addLine` table, otherwise **Base fare** and **Fare per mile**.

### Every other map

Without stops of its own, a map gets one at each of its spawn regions: the towns the new-game screen offers, read from `spawnregions.lua` or a town folder's `spawnpoints.lua`.
- **The hub:** the town with the most spawn points.
- **Local lines:** the other towns take the two local lines in turn.
- **The Megabust link:** the biggest of the other towns.
- **Which maps:** every map folder in the save (a server's `Map=` line) and every installed, enabled map. A folder that only holds towns and borrows another folder's ground (its `map.info` says `lots=`) belongs to that folder's map, as vanilla Kentucky's town folders and Real USA's towns do. Nothing is matched by map name. The server log says how many stops each map got.
- **No spawn data:** one stop at the `map.info` centre.

**Stops for every map** turns this off.

## Options

Every option is on the **Map to Map Bus** page of the sandbox settings (generated from `sandbox-options.txt`).

| Option | Key | Default (range) | What it does |
| --- | --- | --- | --- |
| Buses running | `Enabled` | on | Off, no bus calls at any stop. |
| Days between buses | `IntervalDays` | 1 (1–90) | Each line within a map calls once every this many days. 1 is every day. 7 is once a week. |
| Days between map-to-map buses | `LinkIntervalDays` | 1 (1–90) | The buses between maps (the express and the cheap links) call once every this many days. 1 is daily, so there's always a way back. |
| First bus day | `FirstDay` | 0 (0–365) | Day of the first bus, counted in calendar days. Day 0 is the date the game starts. |
| Bus waits dawn to dusk | `DawnToDusk` | off | On, the bus pulls in at dawn and leaves at dusk (they move with the seasons), so there is time to get across a town to the stop. Off, it uses Arrival hour and Hours at the stop. |
| Arrival hour | `ArrivalHour` | 6 (0–23) | Hour of the day (0-23) the bus pulls in, when Bus waits dawn to dusk is off. |
| Hours at the stop | `WaitHours` | 18 (1–24) | How long the bus waits before it leaves without you, when Bus waits dawn to dusk is off. |
| Ride length without coordinates (hours) | `TravelHours` | 6 (0–48) | For a ride to another map when either stop doesn't say where it is in the real world. Within one map, a tile counts as a metre. Otherwise the ride takes the real distance at the bus speed. |
| Fare item | `FareItem` | Base.Money | Full item type the driver takes, for example Base.Money. |
| Base fare | `FareCount` | 10 (0–1000) | The base fare on lines added by other mods that don't set their own (the four built-in lines have their own fare options). A ride costs this plus Fare per mile. |
| Fare per mile | `FarePerMile` | 0.08 (0–16) | Added to the base fare for every mile of a ride, on lines added by other mods that don't set their own. Rounded to whole fare items. |
| Local lines | `LocalLines` | on | On, the local lines (Slow Hound, Trailwaze) run between the stops on their route within a map, the hub among them. Off, buses only go to other maps: Doxson Sprint hub to hub, Megabust from its link towns. |
| Stop size (tiles) | `StopRadius` | 12 (2–50) | For stops with no booth: how close to the stop you must stand to catch the bus. At a booth, right-click the booth or the bus, or press the interact key beside them. |
| Slow Hound line | `SlowHound` | on | Off, this line never calls; its stops show it as not running. |
| Slow Hound day shift | `SlowHoundOffset` | 0 (0–89) | Days after the first bus day this line starts calling. |
| Slow Hound: base fare | `SlowHoundFare` | 2 (0–1000) | What every Slow Hound ride costs before distance, in the fare item. A ride costs this plus Slow Hound: fare per mile times its length. |
| Slow Hound: fare per mile | `SlowHoundFarePerMile` | 0.40 (0–16) | Added to the Slow Hound base fare for every mile of the ride (the real distance, or the ride length at the bus speed for stops that don't say where they are). Rounded to whole fare items. |
| Doxson Sprint line | `DoxsonSprint` | on | Off, this line never calls; its stops show it as not running. |
| Doxson Sprint day shift | `DoxsonSprintOffset` | 0 (0–89) | Days after the first bus day this line starts calling. |
| Doxson Sprint: base fare | `DoxsonSprintFare` | 20 (0–1000) | What every Doxson Sprint ride costs before distance, in the fare item. A ride costs this plus Doxson Sprint: fare per mile times its length. |
| Doxson Sprint: fare per mile | `DoxsonSprintFarePerMile` | 0.13 (0–16) | Added to the Doxson Sprint base fare for every mile of the ride (the real distance, or the ride length at the bus speed for stops that don't say where they are). Rounded to whole fare items. |
| Megabust line | `Megabust` | on | Off, this line never calls; its stops show it as not running. |
| Megabust day shift | `MegabustOffset` | 0 (0–89) | Days after the first bus day this line starts calling. |
| Megabust: base fare | `MegabustFare` | 10 (0–1000) | What every Megabust ride costs before distance, in the fare item. A ride costs this plus Megabust: fare per mile times its length. |
| Megabust: fare per mile | `MegabustFarePerMile` | 0.06 (0–16) | Added to the Megabust base fare for every mile of the ride (the real distance, or the ride length at the bus speed for stops that don't say where they are). Rounded to whole fare items. |
| Trailwaze line | `Trailwaze` | on | Off, this line never calls; its stops show it as not running. |
| Trailwaze day shift | `TrailwazeOffset` | 0 (0–89) | Days after the first bus day this line starts calling. |
| Trailwaze: base fare | `TrailwazeFare` | 3 (0–1000) | What every Trailwaze ride costs before distance, in the fare item. A ride costs this plus Trailwaze: fare per mile times its length. |
| Trailwaze: fare per mile | `TrailwazeFarePerMile` | 0.40 (0–16) | Added to the Trailwaze base fare for every mile of the ride (the real distance, or the ride length at the bus speed for stops that don't say where they are). Rounded to whole fare items. |
| Stops for every map | `AutoStops` | on | A map with no bus stops of its own gets one at each of its spawn locations (the towns the new-game screen offers), or one at its centre if it has none. |
| Bus speed (mph) | `BusSpeedMph` | 45 (6–125) | Driving speed. A ride takes the distance between stops at this speed, plus Time at stops, and the clock moves forward by that much. |
| Shortest ride (seconds) | `MinRideSeconds` | 60 (0–300) | The ride screen stays up at least this long, however fast the new map loads. |
| Arrival grace (seconds) | `ArrivalGraceSeconds` | 10 (0–60) | After a ride, for this long zombies don't notice the rider, nothing can hurt them, and zombies close by let go and stand idle, so the rider can walk away from the stop. 0 turns it off. |
| Grace: calm zombies within (tiles) | `GraceCalmRadius` | 18 (0–60) | During the arrival grace, zombies this close to the rider drop their target and stand idle until it ends. 0 calms none. |
| Boarding wait (seconds) | `BoardingWaitSeconds` | 120 (0–600) | On a server with other players online, a bus a rider has paid for waits this long at the stop for others to get on; the riders aboard are safe and can get off for a refund until it leaves. Alone on the server, or in single player, it leaves at once. 0 never waits. |
| Arrival: clear zombies within (tiles) | `ArrivalClearRadius` | 8 (0–30) | For the first 10 seconds after a rider steps off, zombies this close to them are taken away (scattered by the bus), so a crowded stop can't pin them. 0 clears none. |
| Longest wait for the stop (seconds) | `StopHoldSeconds` | 30 (0–600) | After the shortest ride, the ride screen holds up to this much longer while the destination's booth and bus are put in. Then it lifts anyway. |
| Server works on a destination (seconds) | `StopReadySeconds` | 180 (10–1800) | From the bus leaving, the server keeps putting the destination's booth and bus in for up to this long, as its ground loads. |
| Booth after ground loads (seconds) | `StopLoadSeconds` | 60 (5–600) | When a stop's ground loads, its booth and bus are put in within this long, with nobody needed near. |
| Wait for a landing spot (seconds) | `LandingWaitSeconds` | 15 (1–120) | After the rider is moved to the destination, how long to wait for open ground to stand on before landing them anyway. |
| Bay kept clear after stepping off (seconds) | `StepOffClearSeconds` | 10 (0–120) | After the rider steps off, zombies are kept out of the bus bay around them this long. |
| Give up a departure (seconds) | `DepartGiveUpSeconds` | 60 (10–600) | A rider waiting for a shared bus that never leaves is refunded this long after its departure time. |
| Ticket lasts (minutes) | `TicketMinutes` | 30 (1–240) | An open ticket lapses after this long; a rider who dropped mid-ride is settled then. |
| Most zombies calmed per rider | `CalmMax` | 400 (0–5000) | During a ride and the arrival grace, at most this many zombies round one rider are calmed. |
| Stops tended within (tiles) | `StopTendTiles` | 70 (20–300) | The timetable puts up booths and parks buses at stops within this many tiles of a player. |
| Ride toll: hunger an hour | `TollHungerPerHour` | 0.015 (0–1) | Hunger added for each hour on the bus (scaled by Ride toll). 0.015 is an ordinary day's rate. |
| Ride toll: thirst an hour | `TollThirstPerHour` | 0.025 (0–1) | Thirst added for each hour on the bus (scaled by Ride toll). 0.025 is an ordinary day's rate. |
| Ride toll: tiredness an hour | `TollFatiguePerHour` | 0.02 (0–1) | Tiredness added for each hour on the bus (scaled by Ride toll). 0.02 is an ordinary day's rate. |
| Ride toll: boredom an hour | `TollBoredomPerHour` | 1.5 (0–50) | Boredom added for each hour on the bus (scaled by Ride toll). 1.5 is an ordinary day's rate. |
| Time at stops (hours) | `StopHours` | 0.5 (0–12) | Added to every trip's driving time (distance at the bus speed) for stops along the way. |
| Rides take time | `AdvanceClock` | on | On, the clock moves forward by the trip's length when you arrive (single player only: on a server the clock is shared, so it doesn't move for one rider). Off, you arrive at the hour you left. |
| Ride toll (percent of a day's rate) | `RideToll` | 100 (0–300) | How much hunger, thirst, tiredness and boredom the hours on the bus cost you, also on a server where the clock doesn't move. 100 is an ordinary day's rate, 0 none. |
| Bus stop booths | `Booths` | on | Builds a ticket booth at each stop as soon as its ground first loads, clearing grass and bushes where it goes. Off, stops are served within Stop size of their spot and no bus parks or sounds its horn. Booths already built stay. |
| Booth search (tiles) | `BoothSearchTiles` | 40 (8–80) | How far from a stop's point a booth may go, for stops with no booth spot of their own. Capped at what is loaded round a player standing at the stop (about 44 tiles in single player). |
| Bus parks at the stop | `ParkedBus` | on | While a line's bus is in, it stands beside the booth (it waits for its bay to clear of cars, zombies and people, and is put in as its ground loads). Off, no parked bus and no horn. |
| Bus horn | `BusHorn` | on | The parked bus gives a short "beep beep" when it pulls in on its timetable, and as an arriving rider's ride screen lifts (needs Bus parks at the stop). |
| Horn draws zombies (tiles) | `HornZombieRadius` | 30 (0–150) | How far away zombies hear the horn. 0: they don't. |
| Say when the bus is in | `Announce` | on | A message over your head when a bus pulls in at the stop you're at. |
| Bus news | `BusNews` | on | When a line's bus pulls in, every player is told, wherever they are (on a server, everyone online). |

## Multiplayer

- **The ticket office is the server:** it checks the timetable, takes the fare, issues a ticket, and gives the fare back if a ride fails. One open ticket per rider.
- **Booths and buses:** they live in the server's save and are sent to players when they change.
- **Riders are moved and kept safe by the server:** the client asks, and the server teleports the rider the way its own admin teleport does (so anti-cheat knows it was meant), makes them a ghost that can't be hurt, and calms the zombies around them during the grace. Only a rider with an open ticket, and only to their ticket's stop. A rider who drops mid-ride is made normal again the next time the server sees them. This needs ZombieBuddy and this mod's Java on the server too; without them, the rider's own client does the moving, as in single player. Tested on a local dedicated server (Project Zomboid Dedicated Server, Build 42.22) with default anti-cheat, as a normal player.
- **Adding a map mid-game:** single player only. On a server, the admin enables the maps.
- **The clock:** shared on a server, so it doesn't jump for one rider; the hours on the bus still cost hunger, thirst and tiredness (Ride toll). The ride's tooltip says so.
- **Tickets:** one open ticket per rider (per account and character, whatever a client claims). A failed ride is refunded, but only before the rider reached the other stop. A rider who disconnects mid-ride gets that ticket settled when they next buy one: refunded if they never arrived. An open ticket lapses after 30 minutes (Ticket lasts). A ticket that lapses before its rider arrived is refunded; if the rider is offline then, the fare waits for them and is paid the next time they are online. A server restart before that loses the refund.
- **Safe only while riding:** a rider is safe while aboard at the stop (through the shared bus's wait, then a minute for the trip) and behind the ride screen on arrival. Walking off the stop before the bus leaves ends the ride; straight away, that's a change of mind and the fare comes back. A rider kept safe without ever arriving loses the fare. Getting off after more than half a minute aboard is refunded once every ten minutes.
- **What a modified client can't do:** move a rider anywhere but their ticket's stop (at most three moves, at the stop's own level, and not before their bus leaves), stay a ghost that can't be hurt past the ride, clear zombies anywhere but where they landed, send the server booth data (only the server places booths), break a booth with a sledgehammer, get a refund after arriving, open a second ticket, or flood the server (excess commands are ignored and logged once a minute).
- **Logs:** the server prints a `[MapToMapBus]` line for each ticket sold, refused, refunded or used, each booth placed, each bus parked or gone, and each wreck cleared from a bay.

## Maps that would overlap

Many maps sit on the same spot: Real USA covers the whole country, including where Kentucky and Springfield are. Loaded together, the first listed map would hide the others wherever they meet. So the bus mod moves a map that would land on another to free ground nearby, before the world loads. Nothing on disk is copied or changed.

- **What counts as one map:** a folder plus every folder linked to it by `lots=` in map.info (town folders that stand on a map's ground, add-ons that patch it). These are moved together, and overlaps inside one are left as their author made them.
- **Which one moves:** the map list's order decides (a server's `Map=` line). Maps listed first keep their place; a later one that would overlap moves by whole cells to the nearest free ground, with a cell of space around it. List the maps whose own scripts use fixed spots first: vanilla Kentucky (its stash and town maps point at fixed places), and any map with a lot of its own scripting.
- **What moves with it:** its ground and buildings, zones, spawn points and regions, world map, map images, street names, the spawn screen's view, and the bus stops registered for it.
- **What doesn't:** a map's own scripts that use fixed spots (for example Real USA's places, airstrips and weather), and `WorldGenOverride.lua`. Those mods can ask how far the map moved: `MapToMapBus.shiftOf("Folder Name")` in Lua returns the shift in tiles (0, 0 when it wasn't moved), as does `MapToMapBusJava.shiftX(dir)` / `shiftY(dir)`.
- **It's fixed for a world:** a server and its players work it out the same way from the map list, so keep the list's order and add new maps at the end. In single player the save keeps where each map went, so maps added later never move the ones already there. A save made before this existed keeps its maps where they were.
- **Each world its own world map:** with several maps loaded side by side, the world map and mini map are framed to the map you're standing in, and open on you. After a ride to another map they switch: the world map the next time it opens, the mini map within a couple of seconds. A map's place names (its `worldmap-annotations.lua`) move with it, so one map's names never land on another.
- **The log** says which maps moved and by how much.

## Good to know

- **Booths and buses are in before you are:** a stop's booth is built, and its bus parks, as soon as the ground it stands on is loaded. That's when a server starts for the stop players spawn at, and while an arriving rider's ride screen is still up, so both are there when you see the stop. After that, the timetable tends stops within 70 tiles of a player (Stops tended within). Bus news goes out when the bus is due, wherever the players are.
- **A booth clears its ground:** grass and bushes where it stands go (never crops), and a wreck the map left in the bus bay is removed. A car anyone has driven, moved or kept things in stays, and the bus waits for it to leave. A booth never goes up on another stop's booth, and a bus never parks over something built in its bay. Zombies standing in the bay hold a timetabled bus back; for a rider arriving they're taken away, so the bus is in when the ride screen lifts.
- **The bus waits for its bay:** a car, a zombie or a person standing in the bay keeps the bus from parking until they move.
- **No booth room:** a stop with no open ground near it has no booth and no parked bus; it is served anywhere within Stop size of its spot.

## Limits

- **Ride screen lettering:** its pixel font has Latin letters only; other scripts (Cyrillic, Greek, CJK) in a stop or map name show as `?` there. Menus and tooltips use the game's own font.
- **Overlapping maps:** see [Maps that would overlap](#maps-that-would-overlap). If no free ground is found within 2000 cells, the map stays where it is: each cell is then the first listed map's, and a stop standing on another map's ground isn't offered (the log names each one).
- **The world grid:** it's sized at load to fit every enabled map. This is one-time, and the explored world map is kept. A map enabled after a save was last loaded needs one load of that save before the bus can reach it.

## Self-test (for testing a build)

Put a file named `MapToMapBus_selftest.txt` in the game's `Lua` folder (`Zomboid/Lua`; on a dedicated server, `<cachedir>/Lua`). Once the world is up, the bus mod checks it from the inside and writes each result to the console as `[MapToMapBus] SELFTEST PASS|FAIL ...`, and to `MapToMapBus_selftest_<server|client|sp>.txt` in the same folder, ending with `DONE pass=N fail=M`. Delete the file to turn it off; players never see any of it.

- **Server (or single player):** every map's cells show its own ground inside the world grid; 200 zones of each moved map are where it now is; every stop stands on its own map's ground and is served; each map has stops; the express links every hub; sampled spawn points land on their own map.
- **Client (or single player), about five seconds in:** the same, plus each moved map's world map data, map image and streets sit where the map now is. On a server, also that client and server put the maps in the same places.

It can't check what needs eyes: the ride screen, menus, the booth and how the world map looks.

## How fast is it

Measured adding a large map mod (7,425 cells, about 149,000 buildings, about 188,000 zones) to a Kentucky save:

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
| `java/src/maptomapbus/` | The Java side: live mount, zone reader and import, ride screen and its scene, clock, grid bounds, explored-map fix, maps moved apart (`Relocate`), the self-test, the body pause on the bus, and `PatchFix` (makes sure every game class the mod patches is patched) |
| `java/test/` | `RenderPreview` renders a ride-screen frame to a PNG, `ClipPreview` a clip; `ZoneFileCheck` times the zone reader on a map. No game needed |
| `docs/DESIGN.md` | How it works, why, and the in-game test results |
| `docs/ride-screen-preview.html` | Browser preview of the ride screen |
| `tests/test_map_to_map_bus.py` | Mock-runtime Lua tests: timetable, routes, tickets, zones, options, news, timetable window (needs `pip install lupa`) |
| `tests/test_booths.py` | Booth placement, the parked bus, the horn and arrival timing, against a mock world |
| `tools/build_java.py` | Builds the jar. Refuses one whose hook code calls anything non-public |
| `tools/make_tiles.py` | Draws the booth and bus tiles and writes the tile pack (`docs/tiles-preview.png`) |
| `tools/review_stops.py` | Reads a map's cells around each stop and finds booth spots off the road with the bay on the street; draws `docs/stops/<id>.png` (dev tool, needs KnoxMap's `knoxlots.exe`) |
| `tools/install.py` | Copies the mod into `~/Zomboid/mods/MapToMapBus` (`--dest` elsewhere, `--check` lists drift, `--prune` removes leftovers) |

Ahmi Pixel, the ride screen's font, is by Ahmi Darrow under the SIL Open Font License 1.1 (`MapToMapBus/42/media/MapToMapBus/AhmiPixel/`).
