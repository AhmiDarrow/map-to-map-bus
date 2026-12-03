"""Booth placement and the parked bus, against a mock world.

    python tests/test_booths.py      (needs pip install lupa)
"""
from __future__ import annotations

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import test_map_to_map_bus as h  # noqa: E402

WORLD = r"""
LOTS = List({ "Testville", "Muldraugh, KY" })
-- A grass world, a building over the stop's own spot, a street to the south.
SQUARES = {}
BLOCK = { x0 = 51733, x1 = 51747, y0 = 47536, y1 = 47550 }
STREET_Y = { [47553] = true, [47554] = true }
local function obj(name)
    local o = { md = {} }
    o.sprite = { getName = function() return name end }
    function o:getSprite() return self.sprite end
    function o:getModData() return self.md end
    function o:hasModData() return next(self.md) ~= nil end
    function o:hasProperty() return false end
    return o
end
IsoObject = { new = function(cell, sq, name) return obj(name) end }
function getSprite(name) return name:find("^maptomapbus_01_") and {} or nil end
function instanceof() return false end
function getSoundManager() return { PlayWorldSound = function() HORNS = (HORNS or 0) + 1 end } end
function addSound() end
IsoFlagType = { water = "water" }
function makeSquare(x, y, z)
    local sq = { x = x, y = y, z = z, objs = {} }
    local street = STREET_Y[y]
    sq.floor = obj(street and "blends_street_01_0" or "blends_natural_01_16")
    table.insert(sq.objs, sq.floor)
    -- Lane lines on the street: ground paint, not an obstacle.
    if street then table.insert(sq.objs, obj("street_trafficlines_01_0")) end
    if x >= BLOCK.x0 and x <= BLOCK.x1 and y >= BLOCK.y0 and y <= BLOCK.y1 then
        table.insert(sq.objs, obj("walls_exterior_house_01_0"))
    end
    function sq:getX() return self.x end
    function sq:getY() return self.y end
    function sq:getZ() return self.z end
    function sq:getFloor() return self.floor end
    function sq:isOutside() return true end
    function sq:getVehicleContainer() return self.vehicle end
    function sq:getMovingObjects() return List(self.movers or {}) end
    function sq:getObjects() return List(self.objs) end
    function sq:AddTileObject(o) table.insert(self.objs, o) end
    function sq:RemoveTileObject(o) for i, x in ipairs(self.objs) do if x == o then table.remove(self.objs, i) return end end end
    function sq:RecalcAllWithNeighbours() end
    return sq
end
VEHICLES = {}
CELL = { getGridSquare = function(_, x, y, z)
    if z ~= 0 then return nil end
    local k = x .. "," .. y
    SQUARES[k] = SQUARES[k] or makeSquare(x, y, z)
    return SQUARES[k]
end, getVehicles = function() error('a set in B42: not indexable from Lua') end }
-- Directions as the game numbers them: N 0, W 90, S 180, E 270.
IsoDirections = {}
for name, deg in pairs({ N = 0, W = 90, S = 180, E = 270 }) do
    IsoDirections[name] = { name = name, toAngleDegrees = function() return deg end }
end
-- The game's addVehicleDebug: the vehicle's centre on the square's corner.
function addVehicleDebug(script, dir, skin, sq)
    local v = { script = script, skin = skin, x = sq.x, y = sq.y, md = {}, yaw = nil }
    function v:getScriptName() return self.script end
    function v:getModData() return self.md end
    function v:getId() return 1 end
    function v:getX() return self.x end
    function v:getY() return self.y end
    function v:setAngles(_, y, _) self.yaw = y end
    function v:setRust() end
    function v:permanentlyRemove()
        self.removed = true
        for _, q in pairs(SQUARES) do if q.vehicle == self then q.vehicle = nil end end
        for i, o in ipairs(VEHICLES) do if o == self then table.remove(VEHICLES, i) return end end
    end
    table.insert(VEHICLES, v)
    function v:isRemovedFromWorld() return self.removed == true end
    -- It stands on the squares round its centre.
    for dx = -2, 2 do for dy = -1, 1 do
        local q = getCell():getGridSquare(sq.x + dx, sq.y + dy, 0)
        if q then q.vehicle = v end
    end end
    fire('OnSpawnVehicleEnd', v)
    return v
end
function getCell() return CELL end
STORE = STORE or {}
ModData = { getOrCreate = function(k) STORE[k] = STORE[k] or {} return STORE[k] end,
            exists = function(k) return STORE[k] ~= nil end, transmit = function() SENDS = (SENDS or 0) + 1 end,
            add = function(k, d) STORE[k] = d end }
PLAYER = { getX = function() return 51740 end, getY = function() return 47543 end, getZ = function() return 0 end }
function getNumActivePlayers() return 1 end
function getSpecificPlayer() return PLAYER end
function countOurs()
    local n = 0
    for _, sq in pairs(SQUARES) do
        for _, o in ipairs(sq.objs) do if o:getSprite():getName():find("^maptomapbus_01_") then n = n + 1 end end
    end
    return n
end
"""


def world():
    lua, req = h.runtime()
    lua.execute(WORLD)
    h.load_all(lua, req)
    req("MapToMapBus/MapToMapBus_Sites")
    # The horn is two short taps on a world emitter (MapToMapBus.honk); count honks.
    lua.execute("MapToMapBus.honk = function() HORNS = (HORNS or 0) + 1 end")
    return lua, req


def test_booth_and_bus():
    lua, _ = world()
    e = lua.eval
    lua.execute("setClock(9, 0, 10); fire('EveryOneMinute')")
    booth = e("ModData.getOrCreate('MapToMapBus').booths.tv_depot")
    h.check(booth is not None, "the stop gets a booth once its ground is loaded")
    bx, by, f = booth.x, booth.y, str(booth.f)
    site = (bx - 1, bx + 3, by, by + 3) if f == "S" else (bx, bx + 3, by - 1, by + 3)
    h.check(site[1] < 51733 or site[0] > 51747 or site[3] < 47536 or site[2] > 47550,
            f"the booth stands clear of the building on the stop's spot ({bx},{by} {f})")
    h.check(f == "S" and by + 2 == 47553, "its bus bay is on the street")
    h.check(e("MapToMapBus.stops.tv_depot.x") != 51740 or e("MapToMapBus.stops.tv_depot.y") != 47543,
            "the stop moves to the booth's kerb")
    h.check(e("MapToMapBus.stops.tv_depot.x0") == 51740, "and remembers where it was registered")
    booth_tiles = e("countOurs()")
    h.check(booth_tiles == 6, f"the booth is six tiles ({booth_tiles})")
    lua.execute("setClock(9, 1, 10); fire('EveryOneMinute'); fire('OnTick')")
    h.check(e("#VEHICLES") == 1 and str(e("VEHICLES[1].script")) == "Base.M2M_Bus",
            "on a bus day the Slow Hound's bus, a vehicle, parks in the bay")
    h.check(e("VEHICLES[1].skin") == 0 and str(e("VEHICLES[1].md.MapToMapBus")) == "tv_depot",
            "in the Slow Hound's livery, tagged with its stop")
    h.check(e("VEHICLES[1].yaw") == 90 and e("VEHICLES[1].y") == by + 3,
            "facing east along the kerb, its centre on the bay's centre line")
    h.check(str(e("ModData.getOrCreate('MapToMapBus').buses.tv_depot.line")) == "SlowHound", "and the save knows which")
    h.check((e("HORNS") or 0) == 1, "it sounds its horn once")
    lua.execute("fire('EveryOneMinute'); fire('OnTick')")
    h.check(e("#VEHICLES") == 1 and e("HORNS") == 1, "a minute later nothing changes")
    # Its ground unloads and loads again: the old object is gone, the same bus
    # loads as a new one. It stays (it isn't a stale bus from an old save).
    lua.execute("""OLD = VEHICLES[1]; OLD.removed = true; table.remove(VEHICLES, 1)
        local sq = getCell():getGridSquare(OLD.x, OLD.y, 0)
        local md = OLD.md
        V2 = addVehicleDebug('Base.M2M_Bus', IsoDirections.E, 0, sq)
        V2.md.MapToMapBus, V2.md.MapToMapBusLine = md.MapToMapBus, md.MapToMapBusLine
        fire('OnTick')""")
    h.check(e("#VEHICLES") == 1 and not e("V2.removed"), "a bus that loads again with its ground isn't taken away")
    lua.execute("fire('EveryOneMinute'); fire('OnTick')")
    h.check(e("#VEHICLES") == 1, "and no second bus is parked beside it")
    lua.execute("setClock(9, 1, 13); fire('EveryOneMinute')")
    h.check(e("#VEHICLES") == 0 and e("countOurs()") == 6, "when the window closes the bus is gone, the booth stays")
    h.check(e("ModData.getOrCreate('MapToMapBus').buses.tv_depot") is None, "and the save forgets it")
    # A bus from an old save, loaded after its line left: taken away.
    lua.execute("""V = addVehicleDebug('Base.M2M_Bus', IsoDirections.E, 0, getCell():getGridSquare(1, 1, 0))
        V.md.MapToMapBus = 'tv_depot'; V.md.MapToMapBusLine = 'SlowHound'; fire('OnTick')""")
    h.check(e("#VEHICLES") == 0, "a stale bus from an old save is taken away when it appears")
    # A stop and a world object: right-clicking a booth tile finds its stop.
    lua.execute("""
        local sq = getCell():getGridSquare(MapToMapBus.stops.tv_depot.booth.x, MapToMapBus.stops.tv_depot.booth.y, 0)
        OURS = sq.objs[#sq.objs]
    """)
    h.check(str(e("MapToMapBus.objectStop(OURS).id")) == "tv_depot", "a booth tile knows its stop")


def test_disabling_service_clears_the_parked_bus():
    lua, _ = world()
    e = lua.eval
    lua.execute("setClock(9, 0, 10); fire('EveryOneMinute')")
    h.check(e("#VEHICLES") == 1, "a bus is parked before disabling service")
    lua.execute("SandboxVars.MapToMapBus.Enabled = false; fire('EveryOneMinute')")
    h.check(e("#VEHICLES") == 0 and e("ModData.getOrCreate('MapToMapBus').buses.tv_depot") is None
            and e("countOurs()") == 6, "disabling service clears the bus and its save record and keeps the booth")


def test_arrival_puts_up_booth_and_bus_at_once():
    lua, _ = world()
    e = lua.eval
    lua.execute("""setClock(9, 1, 10)
        fire('OnClientCommand', MapToMapBus.MOD_ID, 'arriving', PLAYER, { stop = 'tv_depot', playerNum = 0 })
        for i = 1, 10 do fire('OnTick') end""")
    h.check(e("MapToMapBus.stops.tv_depot.booth") is None,
            "'arriving' from a player with no ticket to that stop is ignored")
    # The ticket office hurries the stop for a rider whose ticket goes there.
    lua.execute("""MapToMapBus.hurryStop('tv_depot')
        for i = 1, 10 do fire('OnTick') end""")
    h.check(e("MapToMapBus.stops.tv_depot.booth") is not None,
            "a rider arriving gets the booth put up within a few ticks, not at the next game minute")
    h.check(e("#VEHICLES") == 1 and e("MapToMapBus.busInBay(MapToMapBus.stops.tv_depot)") is not None,
            "and the bus that is due parked in its bay")
    lua.execute("for i = 1, 30 do fire('OnTick') end")
    h.check(e("#VEHICLES") == 1, "once both are in it stops looking (no second bus)")


def test_booth_goes_up_as_its_ground_loads():
    lua, _ = world()
    e = lua.eval
    lua.execute("""setClock(9, 1, 13)
        fire('LoadGridsquare', getCell():getGridSquare(1, 1, 0))
        for i = 1, 10 do fire('OnTick') end""")
    h.check(e("MapToMapBus.stops.tv_depot.booth") is None, "a square far from any stop loading does nothing")
    lua.execute("""local s = MapToMapBus.stops.tv_depot
        fire('LoadGridsquare', getCell():getGridSquare(s.x, s.y, 0))
        for i = 1, 10 do fire('OnTick') end""")
    h.check(e("MapToMapBus.stops.tv_depot.booth") is not None,
            "the stop's ground loading puts its booth up within a few ticks, with no game minute passing")
    h.check(e("#VEHICLES") == 0, "and no bus outside its window")


def test_booth_goes_up_with_nobody_near():
    """Fresh world: a stop's ground loads before any player is seen near it (server start, a rider on the way)."""
    lua, _ = world()
    e = lua.eval
    lua.execute("""setClock(9, 1, 10)
        PLAYER = { getX = function() return 1 end, getY = function() return 1 end, getZ = function() return 0 end }
        local s = MapToMapBus.stops.tv_depot
        fire('LoadGridsquare', getCell():getGridSquare(s.x, s.y, 0))
        for i = 1, 10 do fire('OnTick') end""")
    h.check(e("MapToMapBus.stops.tv_depot.booth") is not None,
            "its booth goes up as soon as its ground is in, before anyone is near")
    h.check(e("#VEHICLES") == 1, "and a due bus parks, so both are there when the player loads in")
    lua.execute("""setClock(9, 2, 10); fire('EveryOneMinute')""")
    h.check(e("#VEHICLES") == 1, "the minute update leaves it be (nobody near: nothing to tend)")


def test_timings_are_sandbox_options():
    lua, _ = world()
    e = lua.eval
    h.check(e("MapToMapBus.rideHurryMs()") == 180000, "a ride's destination is worked on for 3 minutes by default")
    lua.execute("SandboxVars.MapToMapBus.StopReadySeconds = 45")
    h.check(e("MapToMapBus.rideHurryMs()") == 45000, "and for as long as the sandbox says")
    lua.execute("""SandboxVars.MapToMapBus.StopTendTiles = 20; setClock(9, 1, 10)
        PLAYER = { getX = function() return 51740 + 30 end, getY = function() return 47543 end, getZ = function() return 0 end }
        fire('EveryOneMinute')""")
    h.check(e("MapToMapBus.stops.tv_depot.booth") is None, "a player 30 tiles off, stops tended within 20: the timetable leaves it")


def test_bus_honks_as_the_rider_steps_off():
    lua, _ = world()
    e = lua.eval
    lua.execute("""setClock(9, 1, 10); fire('EveryOneMinute'); HORNS = 0
        MapToMapBus.arrivalHorn('tv_depot')""")
    h.check(e("HORNS") == 1, "the bus honks that it's in as the rider's screen lifts (beep beep, heard by the dead)")
    lua.execute("HORNS = 0; MapToMapBus.arrivalHorn('no_such_stop')")
    h.check(e("HORNS") == 0, "an unknown stop: no horn")


def test_destination_waits_for_slow_ground():
    """A ride's destination: its ground streams in slowly; the booth still goes up before the rider lands."""
    lua, _ = world()
    e = lua.eval
    lua.execute("""setClock(9, 1, 10)
        NOW = 1000000; getTimestampMs = function() return NOW end
        PLAYER = { getX = function() return 1 end, getY = function() return 1 end, getZ = function() return 0 end }
        -- Nothing of the stop's ground is in yet.
        local realCell = CELL
        GROUNDIN = false
        CELL = { getGridSquare = function(c, x, y, z)
                    if not GROUNDIN and math.abs(x - 51740) < 40 and math.abs(y - 47543) < 40 then return nil end
                    return realCell.getGridSquare(c, x, y, z) end,
                 getVehicles = realCell.getVehicles }
        MapToMapBus.hurryStop('tv_depot', true, MapToMapBus.rideHurryMs())
        for i = 1, 10 do NOW = NOW + 10000; fire('OnTick') end""")
    h.check(e("MapToMapBus.stops.tv_depot.booth") is None, "while its ground hasn't loaded there's nothing to build on")
    lua.execute("""GROUNDIN = true; NOW = NOW + 20000
        for i = 1, 10 do fire('OnTick') end""")
    h.check(e("MapToMapBus.stops.tv_depot.booth") is not None,
            "its ground in after 2 minutes of the ride: the booth goes up then (no 20 s give-up), before the rider lands")


def test_arrival_clears_zombies_from_the_bay():
    lua, _ = world()
    e = lua.eval
    lua.execute("""setClock(9, 1, 13); fire('EveryOneMinute')
        local s = MapToMapBus.stops.tv_depot
        local b, L = s.booth, MapToMapBus.LAYOUT[s.booth.f]
        BAYSQ = getCell():getGridSquare(b.x + L.bus[1] + 1, b.y + L.bus[2] + 1, 0)
        ZED = { zombie = true }
        function ZED:removeFromWorld() self.gone = true end
        function ZED:removeFromSquare() BAYSQ.movers = {} end
        BAYSQ.movers = { ZED }
        instanceof = function(o, cls) return cls == 'IsoZombie' and type(o) == 'table' and o.zombie == true end
        setClock(9, 1, 10)
        MapToMapBus.hurryStop('tv_depot')
        for i = 1, 20 do fire('OnTick') end""")
    h.check(e("MapToMapBus.stops.tv_depot.booth") is not None and e("#VEHICLES") == 0 and not e("ZED.gone"),
            "a zombie in the bay holds a timetabled bus back (it waits for the bay to clear)")
    lua.execute("""MapToMapBus.hurryStop('tv_depot', true)
        for i = 1, 20 do fire('OnTick') end""")
    h.check(e("ZED.gone") is True and e("#VEHICLES") == 1,
            "for an arriving rider the zombie is taken away and the bus parks at once")


def test_no_lua_next():
    """PZ's Lua (Kahlua) has no next(); the test runtime does, so check the source."""
    import re
    root = Path(__file__).resolve().parents[1] / "MapToMapBus"
    bad = [f"{f.name}:{i}" for f in root.rglob("*.lua")
           for i, line in enumerate(f.read_text(encoding="utf-8").splitlines(), 1)
           if re.search(r"(?<![.:\w])next\s*\(", line.split("--")[0])]
    h.check(not bad, f"no next() in the mod's Lua ({', '.join(bad)})")


def test_reload_moves_stop():
    lua, _ = world()
    lua.execute("""STORE = { MapToMapBus = { booths = { tv_depot = { x = 51700, y = 47600, z = 0, f = 'E' } }, buses = {} } }""")
    lua.execute("fire('OnInitGlobalModData')")
    h.check(lua.eval("MapToMapBus.stops.tv_depot.x") == 51701 and lua.eval("MapToMapBus.stops.tv_depot.y") == 47601,
            "after a load the stop is at its booth's kerb again")


def test_moved_map_stop_stays_on_its_booth():
    """A load of a moved map: the saved booth is in moved coordinates, so the stop is not moved again."""
    lua, _ = world()
    e = lua.eval
    lua.execute("""MapToMapBusJava = { shiftX = function(d) return 0 end,
        shiftY = function(d) if d == 'Testville' then return 1000 end return 0 end }
        STORE = { MapToMapBus = { booths = { tv_depot = { x = 51700, y = 48600, z = 0, f = 'E' } }, buses = {} } }""")
    lua.execute("fire('OnInitGlobalModData')")
    lua.execute("MapToMapBus.ensureAutoStops(); MapToMapBus.ensureAutoStops()")
    h.check(e("MapToMapBus.stops.tv_depot.x") == 51701 and e("MapToMapBus.stops.tv_depot.y") == 48601,
            "the stop stays on its booth's kerb")
    h.check(e("MapToMapBus.stops.tv_depot.y0") == 47543 + 1000, "its registered spot moves with the map")


def test_booth_data_only_from_the_server():
    """Clients can send global mod data: a server never takes booths from one, and a client skips bad records."""
    lua, _ = world()
    e = lua.eval
    lua.execute("fire('OnInitGlobalModData')")
    x, y = e("MapToMapBus.stops.tv_depot.x"), e("MapToMapBus.stops.tv_depot.y")
    lua.execute("""isServer = function() return true end
        fire('OnReceiveGlobalModData', 'MapToMapBus', { booths = { tv_depot = { x = 1, y = 1, z = 7, f = 'S' } }, buses = {} })""")
    h.check(e("MapToMapBus.stops.tv_depot.x") == x and e("MapToMapBus.stops.tv_depot.y") == y,
            "a server ignores booths sent by a client")
    lua.execute("""isServer = function() return false end
        fire('OnReceiveGlobalModData', 'MapToMapBus', { booths = { tv_depot = { x = 'a', y = 1, z = 0, f = 'Q' } }, buses = {} })""")
    h.check(e("MapToMapBus.stops.tv_depot.x") == x, "a client skips a malformed booth record instead of failing")


def test_registered_spot():
    lua, _ = world()
    e = lua.eval
    # A spot 30 tiles from the stop, on open ground with its bay on the street.
    lua.execute("""MapToMapBus.addStop{ id = 'tv_fixed', name = 'Fixed', map = 'Testville', x = 51700, y = 47552,
        lines = { 'SlowHound' }, booth = { x = 51699, y = 47551, f = 'S' } }
        PLAYER.getX = function() return 51700 end
        getCell():getGridSquare(51700, 47552, 0).movers = { PLAYER }""")
    h.check(e("MapToMapBus.stops.tv_fixed.boothAt.x") == 51699 and e("MapToMapBus.stops.tv_fixed.booth") is None,
            "addStop keeps a registered booth spot apart from the standing booth")
    lua.execute("setClock(9, 0, 10); fire('EveryOneMinute')")
    b = e("ModData.getOrCreate('MapToMapBus').booths.tv_fixed")
    h.check(b is not None and (b.x, b.y, str(b.f)) == (51699, 47551, "S"), "the booth goes on the registered spot even when a rider is already on its kerb")
    # A registered spot that is blocked falls back to a search.
    lua.execute("""MapToMapBus.addStop{ id = 'tv_blocked', name = 'Blocked', map = 'Testville', x = 51680, y = 47552,
        lines = { 'SlowHound' }, booth = { x = 51740, y = 47540, f = 'S' } }
        PLAYER.getX = function() return 51680 end""")
    lua.execute("fire('EveryOneMinute')")
    b = e("ModData.getOrCreate('MapToMapBus').booths.tv_blocked")
    h.check(b is not None and not (b.x == 51740 and b.y == 47540), "a blocked registered spot falls back to a nearby search")


def test_cars_in_the_bay():
    lua, _ = world()
    e = lua.eval
    lua.execute("""
        function car(used)
            REMOVED = REMOVED or {}
            local v = { used = used }
            function v:isPreviouslyEntered() return self.used end
            function v:isPreviouslyMoved() return false end
            function v:getDriver() return nil end
            function v:getMaxPassengers() return 4 end
            function v:getCharacter() return nil end
            function v:permanentlyRemove() table.insert(REMOVED, self) end
            return v
        end
        MapToMapBus.addStop{ id = 'tv_car', name = 'Car', map = 'Testville', x = 51700, y = 47552,
            lines = { 'SlowHound' }, booth = { x = 51699, y = 47551, f = 'S' } }
        PLAYER.getX = function() return 51700 end
        MYCAR = car(true)
        getCell():getGridSquare(51700, 47553, 0).vehicle = MYCAR""")
    lua.execute("setClock(9, 0, 10); fire('EveryOneMinute')")
    h.check(e("ModData.getOrCreate('MapToMapBus').booths.tv_car") is None and e("#REMOVED") == 0,
            "a car someone has driven, parked in the bay: kept, and the booth waits")
    lua.execute("getCell():getGridSquare(51700, 47553, 0).vehicle = car(false); fire('EveryOneMinute')")
    h.check(e("ModData.getOrCreate('MapToMapBus').booths.tv_car") is not None and e("#REMOVED") == 1,
            "a wreck the map left there: cleared, and the booth goes up")


def test_quiet_when_nothing_changes():
    lua, _ = world()
    e = lua.eval
    lua.execute("setClock(9, 0, 10); fire('EveryOneMinute'); SENDS = 0")
    # As on a server, where every change is sent to the players.
    lua.execute("""isServer = function() return true end; sendServerCommand = function() end
        getOnlinePlayers = function() return List({ PLAYER }) end""")
    for _ in range(5):
        lua.execute("fire('EveryOneMinute')")
    h.check((e("SENDS") or 0) == 0, "no bus due, none parked: nothing sent to players minute after minute")


def test_kentucky_spots():
    lua, _ = world()
    e = lua.eval
    n = e("(function() local n = 0 for id, s in pairs(MapToMapBus.stops) do if id:find('^ky_') and s.boothAt then n = n + 1 end end return n end)()")
    h.check(n == 19, f"all 19 Kentucky stops, Louisville included, carry a checked booth spot ({n})")
    h.check(e("MapToMapBus.stops.ky_louisville.x") == 12640, "Louisville's stop is downtown")


def test_tiles_table():
    lua, _ = world()
    e = lua.eval
    for kind, n in (("booth.S", 6), ("booth.E", 6)):
        h.check(e(f"#MapToMapBus.Tiles.{kind}.parts") == n, f"{kind} has {n} sprites")
    h.check(e("MapToMapBus.busTiles('SlowHound', 'E').w") == 5 and e("MapToMapBus.busTiles('X', 'N').h") == 5,
            "the bus bay is 5 x 2 squares, or 2 x 5 facing north")


if __name__ == "__main__":
    for name, fn in list(globals().items()):
        if name.startswith("test_"):
            fn()
    print("all passed")
