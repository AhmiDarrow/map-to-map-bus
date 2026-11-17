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
CELL = { getGridSquare = function(_, x, y, z)
    if z ~= 0 then return nil end
    local k = x .. "," .. y
    SQUARES[k] = SQUARES[k] or makeSquare(x, y, z)
    return SQUARES[k]
end }
function getCell() return CELL end
STORE = STORE or {}
ModData = { getOrCreate = function(k) STORE[k] = STORE[k] or {} return STORE[k] end,
            exists = function(k) return STORE[k] ~= nil end, transmit = function() SENDS = (SENDS or 0) + 1 end }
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
    lua.execute("setClock(9, 1, 10); fire('EveryOneMinute')")
    h.check(e("countOurs()") == 16, "on a bus day the Slow Hound's bus parks by the booth (10 tiles)")
    h.check(str(e("ModData.getOrCreate('MapToMapBus').buses.tv_depot.line")) == "SlowHound", "and the save knows which")
    h.check((e("HORNS") or 0) == 1, "it sounds its horn once")
    lua.execute("fire('EveryOneMinute')")
    h.check(e("countOurs()") == 16 and e("HORNS") == 1, "a minute later nothing changes")
    lua.execute("setClock(9, 1, 13); fire('EveryOneMinute')")
    h.check(e("countOurs()") == 6, "when the window closes the bus is gone, the booth stays")
    h.check(e("ModData.getOrCreate('MapToMapBus').buses.tv_depot") is None, "and the save forgets it")
    # A stop and a world object: right-clicking a booth tile finds its stop.
    lua.execute("""
        local sq = getCell():getGridSquare(MapToMapBus.stops.tv_depot.booth.x, MapToMapBus.stops.tv_depot.booth.y, 0)
        OURS = sq.objs[#sq.objs]
    """)
    h.check(str(e("MapToMapBus.objectStop(OURS).id")) == "tv_depot", "a booth tile knows its stop")


def test_reload_moves_stop():
    lua, _ = world()
    lua.execute("""STORE = { MapToMapBus = { booths = { tv_depot = { x = 51700, y = 47600, z = 0, f = 'E' } }, buses = {} } }""")
    lua.execute("fire('OnInitGlobalModData')")
    h.check(lua.eval("MapToMapBus.stops.tv_depot.x") == 51701 and lua.eval("MapToMapBus.stops.tv_depot.y") == 47601,
            "after a load the stop is at its booth's kerb again")


def test_registered_spot():
    lua, _ = world()
    e = lua.eval
    # A spot 30 tiles from the stop, on open ground with its bay on the street.
    lua.execute("""MapToMapBus.addStop{ id = 'tv_fixed', name = 'Fixed', map = 'Testville', x = 51700, y = 47552,
        lines = { 'SlowHound' }, booth = { x = 51699, y = 47551, f = 'S' } }
        PLAYER.getX = function() return 51700 end""")
    h.check(e("MapToMapBus.stops.tv_fixed.boothAt.x") == 51699 and e("MapToMapBus.stops.tv_fixed.booth") is None,
            "addStop keeps a registered booth spot apart from the standing booth")
    lua.execute("setClock(9, 0, 10); fire('EveryOneMinute')")
    b = e("ModData.getOrCreate('MapToMapBus').booths.tv_fixed")
    h.check(b is not None and (b.x, b.y, str(b.f)) == (51699, 47551, "S"), "the booth goes exactly on the registered spot")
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
    h.check(n == 12, f"all 12 Kentucky stops, Louisville included, carry a checked booth spot ({n})")
    h.check(e("MapToMapBus.stops.ky_louisville.x") == 12640, "Louisville's stop is downtown")


def test_tiles_table():
    lua, _ = world()
    e = lua.eval
    for kind, n in (("booth.S", 6), ("booth.E", 6), ("bus.Megabust.E", 10), ("bus.Trailwaze.N", 10)):
        h.check(e(f"#MapToMapBus.Tiles.{kind}.parts") == n, f"{kind} has {n} sprites")


if __name__ == "__main__":
    for name, fn in list(globals().items()):
        if name.startswith("test_"):
            fn()
    print("all passed")
