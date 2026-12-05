#!/usr/bin/env python3
"""Mock-runtime tests for Map to Map Bus (MapToMapBus/).

Loads the shared and server Lua into Lua 5.1 (lupa) with mocked Project Zomboid
globals. Run as  python tests/test_map_to_map_bus.py  (exits non-zero on failure).
"""
from __future__ import annotations

import sys
from pathlib import Path

from lupa import lua51

ROOT = Path(__file__).resolve().parent.parent
LUA = ROOT / "MapToMapBus" / "42" / "media" / "lua"

# A made-up map that registers its own stops the way a map mod would.
TESTVILLE = r"""
-- Testville: the depot is the hub and Megabust's link town; North is on the Slow Hound.
MapToMapBus.addStop{ id = "tv_depot", name = "Testville Depot", map = "Testville", x = 51740, y = 47543,
    lines = { "SlowHound", "Trailwaze", "Megabust" }, hub = true }
MapToMapBus.addStop{ id = "tv_north", name = "Testville North", map = "Testville", x = 51740, y = 40000, lines = { "SlowHound" } }
"""

PRELUDE = r"""
function List(t)
    local l = { t = t }
    function l:size() return #self.t end
    function l:get(i) return self.t[i + 1] end
    function l:contains(v) for _, x in ipairs(self.t) do if x == v then return true end end return false end
    return l
end
Events = setmetatable({}, { __index = function(t, k)
    local e = { list = {} }
    e.Add = function(f) table.insert(e.list, f) end
    e.Remove = function(f)
        for i = #e.list, 1, -1 do if e.list[i] == f then table.remove(e.list, i) end end
    end
    rawset(t, k, e)
    return e
end })
function fire(name, ...) for _, f in ipairs(Events[name].list) do f(...) end end

-- Modelled on zombie.GameTime: a calendar date (0-based month and day) and a
-- time of day; world age counts from 07:00 and nights survived tick at 07:00.
CLOCK = { y = 1993, m = 6, d = 8, tod = 9, nights = 0 }
START = { y = 1993, m = 6, d = 8 }
local DAYS = { 31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31 }
function getGameTime()
    return {
        getYear = function() return CLOCK.y end, getMonth = function() return CLOCK.m end,
        getDay = function() return CLOCK.d end, getTimeOfDay = function() return CLOCK.tod end,
        getStartYear = function() return START.y end, getStartMonth = function() return START.m end,
        getStartDay = function() return START.d end,
        getWorldAgeHours = function()
            return CLOCK.nights * 24 + (CLOCK.tod >= 7 and CLOCK.tod - 7 or CLOCK.tod + 17)
        end,
    }
end
-- Set the clock to `day` calendar days after a game that started at `startHour`, at `hour`.
function setClock(startHour, day, hour)
    local y, m, d = START.y, START.m, START.d + day
    while d >= DAYS[m + 1] do d = d - DAYS[m + 1]; m = m + 1; if m == 12 then m = 0; y = y + 1 end end
    CLOCK.y, CLOCK.m, CLOCK.d, CLOCK.tod = y, m, d, hour
    CLOCK.nights = day + ((startHour < 7 and hour > 7) and 1 or 0) - ((startHour >= 7 and hour < 7) and 1 or 0)
end

LOTS = List({ "Muldraugh, KY" })
function getLotDirectories() return LOTS end
MAPINFO = {}
function getMapInfo(dir) return MAPINFO[dir] end
ACTIVE = List({ "MapToMapBus" })
function getActivatedMods() return ACTIVE end
function isServer() return false end
function isClient() return false end

-- Map files the auto-stop code may read: FILES[path] = Lua source.
FILES = {}
function fileExists(path) return FILES[path] ~= nil end
function reloadLuaFile(path) local f = assert(loadstring(FILES[path])); f() end

-- World groups as the new-game screen sees them; nil = no MapGroups (fallback).
GROUPS = nil
MapGroups = { new = function()
    if not GROUPS then error("no groups") end
    local g = {}
    function g:createGroups() end
    function g:getNumberOfGroups() return #GROUPS end
    function g:getMapDirectoriesInGroup(i) return List(GROUPS[i + 1]) end
    return g
end }

-- As in the game: sendServerCommand only works on a server; in single player
-- replies have to be fired at OnServerCommand directly.
SENT = {}
SERVER_SENT = 0
function sendServerCommand(player, module, command, args)
    if isServer() then table.insert(SENT, { module = module, command = command, args = args }) end
    SERVER_SENT = SERVER_SENT + 1
end
function triggerEvent(name, module, command, args)
    if name == "OnServerCommand" then table.insert(SENT, { module = module, command = command, args = args }) end
end
function sendRemoveItemFromContainer() end

function makePlayer(x, y, money, bundles)
    local items = {}
    for i = 1, money do items[i] = { type = "Base.Money" } end
    for i = 1, bundles or 0 do table.insert(items, { type = "Base.MoneyBundle" }) end
    local inv = {}
    function inv:getCountTypeRecurse(t) local n = 0 for _, it in ipairs(items) do if it.type == t then n = n + 1 end end return n end
    function inv:AddItem(t) table.insert(items, { type = t }) return items[#items] end
    function inv:getFirstTypeRecurse(t)
        for _, it in ipairs(items) do if it.type == t then
            it.getContainer = function() return { DoRemoveItem = function(_, item)
                for i, x in ipairs(items) do if x == item then table.remove(items, i) return end end end } end
            return it end end
    end
    return { getX = function() return x end, getY = function() return y end,
             getVehicle = function() return nil end,
             getInventory = function() return inv end,
             money = function() return inv:getCountTypeRecurse("Base.Money") end,
             bundles = function() return inv:getCountTypeRecurse("Base.MoneyBundle") end }
end
"""


def runtime():
    lua = lua51.LuaRuntime(unpack_returned_tuples=True)
    lua.execute(PRELUDE)
    loaded = set()

    def req(name):
        name = str(name)
        if name in loaded:
            return None
        loaded.add(name)
        for base in (LUA / "shared", LUA / "server"):
            p = base / (name + ".lua")
            if p.is_file():
                lua.execute(p.read_text(encoding="utf-8"))
                return None
        raise RuntimeError(f"require {name}: not found")

    lua.globals().require = req
    return lua, req


def load_all(lua, req, sandbox="{}"):
    lua.execute(f"SandboxVars = {{ MapToMapBus = {sandbox} }}")
    lua.execute("""local o = SandboxVars.MapToMapBus
        if o.ArrivalHour == nil then o.ArrivalHour = 9 end
        if o.WaitHours == nil then o.WaitHours = 3 end""")
    req("MapToMapBus/MapToMapBus_Core")
    req("MapToMapBus/MapToMapBus_Relocate")
    req("MapToMapBus/Stops/Vanilla_Kentucky")
    req("MapToMapBus/Stops/Springfield_Missouri")
    req("MapToMapBus/MapToMapBus_Server")
    lua.execute(TESTVILLE)


def check(cond, msg):
    if not cond:
        print("FAIL:", msg)
        sys.exit(1)
    print("ok  ", msg)


def test_clock_and_timetable():
    lua, req = runtime()
    load_all(lua, req)
    e = lua.eval
    for start in (7, 9, 20, 0, 5):
        lua.execute(f"setClock({start}, 0, {start})")
        check(e("MapToMapBus.dayIndex()") == 0, f"start {start}:00 is day 0")
        lua.execute(f"setClock({start}, 0, 23)")
        check(e("MapToMapBus.dayIndex()") == 0, f"start {start}:00, 23:00 the same day is still day 0")
        lua.execute(f"setClock({start}, 3, 1)")
        check(e("MapToMapBus.dayIndex()") == 3, f"start {start}:00, 01:00 three days on is day 3")
    lua.execute("SandboxVars.MapToMapBus = {}; setClock(9, 0, 6)")
    check(e("""(function()
        for _, line in ipairs(MapToMapBus.lineOrder) do
            if MapToMapBus.interval(line) ~= 1 or not MapToMapBus.isBoarding(line) then return false end
        end
        return true
    end)()"""), "all four lines run daily and board at 06:00 on day zero")
    lua.execute("setClock(9, 0, 23.9)")
    check(e("MapToMapBus.isBoarding('SlowHound')"), "the default window stays open until midnight")
    lua.execute("setClock(9, 1, 0)")
    check(not e("MapToMapBus.isBoarding('SlowHound')") and e("MapToMapBus.nextServiceDay('SlowHound')") == 1,
          "at midnight the next bus is later today")
    lua.execute("SandboxVars.MapToMapBus = { IntervalDays = 7, FirstDay = 1, ArrivalHour = 9, WaitHours = 3 }")
    lua.execute("setClock(9, 1, 9.5)")
    check(e("MapToMapBus.isBoarding('SlowHound')"), "boarding inside 09:00-12:00 window")
    lua.execute("setClock(9, 1, 12)")
    check(not e("MapToMapBus.isBoarding('SlowHound')"), "gone at 12:00")
    check(e("MapToMapBus.nextServiceDay('SlowHound')") == 8, "after the window, next bus is day 8")


def test_late_window_and_disabled_line():
    lua, req = runtime()
    load_all(lua, req, "{ ArrivalHour = 22, WaitHours = 4, Megabust = false }")
    e = lua.eval
    lua.execute("setClock(9, 2, 1)")
    check(e("MapToMapBus.isBoarding('SlowHound')"), "22:00 + 4h window still open at 01:00 next day")
    check(not e("MapToMapBus.isBoarding('Megabust')") and e("MapToMapBus.nextServiceDay('Megabust')") is None,
          "a line switched off never calls")


def test_destinations_follow_loaded_maps():
    lua, req = runtime()
    load_all(lua, req)
    e = lua.eval
    lua.execute("sq = MapToMapBus.stops['tv_depot']; mul = MapToMapBus.stops['ky_muldraugh']")
    # Kentucky-only world: Testville stops are not there at all.
    check(e("MapToMapBus.stopNear(51740, 47543)") is None, "Testville stop hidden in a Kentucky world")
    names = sorted(str(s.name) for s in e("MapToMapBus.destinations(mul, 'SlowHound')").values())
    check(names == ["Louisville East, KY", "Louisville South, KY", "Louisville, KY", "March Ridge, KY",
                    "Muldraugh North, KY", "Rosewood North, KY", "Rosewood, KY", "Valley Station East, KY",
                    "Valley Station, KY", "West Point West, KY", "West Point, KY"],
          "Slow Hound from Muldraugh: the eastern Kentucky towns and the hub, nowhere else")
    check(len(list(e("MapToMapBus.destinations(mul, 'Megabust')").values())) == 0,
          "Megabust has nowhere to go while Kentucky is the only map")
    check(len(list(e("MapToMapBus.destinations(mul, 'DoxsonSprint')").values())) == 0,
          "the express doesn't call at Muldraugh (not a hub)")
    lua.execute("SandboxVars.MapToMapBus.LocalLines = false")
    check(len(list(e("MapToMapBus.destinations(mul, 'SlowHound')").values())) == 0, "with local lines off, no rides within Kentucky")
    lua.execute("SandboxVars.MapToMapBus.LocalLines = nil")
    lua.execute("LOTS = List({ 'Testville', 'Muldraugh, KY' })")
    names = [str(s.name) for s in e("MapToMapBus.destinations(sq, 'DoxsonSprint')").values()]
    check(names == ["Louisville, KY"], "the express runs hub to hub: Testville Depot to Louisville only")
    names = [str(s.name) for s in e("MapToMapBus.destinations(sq, 'Megabust')").values()]
    check(names == ["Muldraugh, KY"], "Megabust links Testville's depot to Muldraugh only")
    names = [str(s.name) for s in e("MapToMapBus.destinations(sq, 'SlowHound')").values()]
    check(names == ["Testville North"], "the Slow Hound stays on its own map")
    lines = [str(x) for x in e("MapToMapBus.linesAt(MapToMapBus.stops['ky_louisville'])").values()]
    check(lines == ["SlowHound", "DoxsonSprint", "Trailwaze"], "Louisville, the hub: both locals and the express")
    check(e("MapToMapBus.stopNear(51745, 47540).id") == "tv_depot", "standing at the depot finds its stop")


def test_builtin_springfield_stops():
    lua, req = runtime()
    lua.execute("""
        LOTS = List({ 'Muldraugh, KY', 'Springfield, Missouri', 'Other Town' })
        GROUPS = { { 'Muldraugh, KY' }, { 'Springfield, Missouri' }, { 'Other Town' } }
        MAPINFO['Springfield, Missouri'] = { title = 'Springfield', zoomX = 51728, zoomY = 47579 }
        MAPINFO['Other Town'] = { title = 'Other Town', zoomX = 30000, zoomY = 1000 }
    """)
    load_all(lua, req)
    e = lua.eval
    check(e("MapToMapBus.stopNear(51728, 47579).id") == "sgf_square",
          "Springfield uses its built-in Park Central Square stop")
    check(e("MapToMapBus.stops['auto:Springfield, Missouri']") is None
          and e("MapToMapBus.stops['auto:Other Town']") is not None,
          "presets suppress Springfield's automatic stop while an unassigned map gets one")
    city = ["sgf_commercial", "sgf_fairgrounds", "sgf_westport", "sgf_evangel", "sgf_massbro", "sgf_mall"]
    for origin, line, expected in [
        ("ky_louisville", "DoxsonSprint", ["sgf_square", "auto:Other Town"]),
        ("ky_muldraugh", "Megabust", ["sgf_battlefield", "auto:Other Town"]),
        ("sgf_square", "Trailwaze", city + ["sgf_battlefield", "sgf_nixa", "sgf_ozark"]),
        ("sgf_square", "SlowHound", city + ["sgf_republic", "sgf_rogersville", "sgf_strafford", "sgf_willard"]),
    ]:
        stops = e(f"MapToMapBus.destinations(MapToMapBus.stops.{origin}, '{line}')").values()
        check(sorted(stop.id for stop in stops) == sorted(expected), f"{line} from {origin} serves the expected stops")
    lua.execute("LOTS = List({ 'Muldraugh, KY' })")
    check(e("MapToMapBus.stopNear(51728, 47579)") is None,
          "Springfield's preset stops are hidden from the ground when its map isn't loaded")


def test_auto_stop_for_unknown_map():
    lua, req = runtime()
    load_all(lua, req)
    e = lua.eval
    lua.execute("""LOTS = List({ 'Some Other Map', 'Muldraugh, KY' })
        MAPINFO['Some Other Map'] = { title = 'Otherton', zoomX = 30000, zoomY = 1000 }""")
    s = e("MapToMapBus.stopNear(30003, 1002)")
    check(s is not None and str(s.name) == "Otherton", "unknown map gets an automatic stop at its map.info center")
    check(e("MapToMapBus.stops['auto:Muldraugh, KY']") is None, "no automatic stop for a map that registered its own")


def test_ticket_office():
    lua, req = runtime()
    load_all(lua, req)
    e = lua.eval
    lua.execute("LOTS = List({ 'Testville', 'Muldraugh, KY' })")

    def ride(x, y, money, frm="tv_depot", to="ky_muldraugh", line="Megabust", bundles=0):
        lua.execute(f"SENT = {{}}; P = makePlayer({x}, {y}, {money}, {bundles})")
        lua.execute(f"fire('OnClientCommand', 'MapToMapBus', 'ride', P, {{ from = '{frm}', to = '{to}', line = '{line}' }})")
        last = e("SENT[#SENT]")
        out = str(last.command), (str(last.args.reason) if last.args.reason else None), e("P.money()")
        if out[0] == "depart" and close:
            lua.execute("fire('OnClientCommand', 'MapToMapBus', 'done', P, { ticket = SENT[#SENT].args.ticket })")
        return out

    close = False
    lua.execute("setClock(9, 5, 10)")
    fare = e("select(2, MapToMapBus.fare('Megabust', MapToMapBus.stops.tv_depot, MapToMapBus.stops.ky_muldraugh))")
    check(fare == 26, f"the Megabust to another map: $10 plus 6c a mile of the ride (270 miles estimated): {fare}")
    cmd, _, left = ride(51740, 47543, 30)
    check(cmd == "depart" and left == 4, "on time with 30 money: departs, fare of 26 taken")
    ticket = e("SENT[#SENT].args.ticket")
    lua.execute(f"fire('OnClientCommand', 'MapToMapBus', 'ride', P, {{ from = 'tv_depot', to = 'ky_muldraugh', line = 'Megabust' }})")
    check(str(e("SENT[#SENT].args.reason")) == "IGUI_MapToMapBus_AlreadyRiding" and e("P.money()") == 4,
          "a second ticket while the first is open: refused, nothing taken")
    lua.execute(f"fire('OnClientCommand', 'MapToMapBus', 'refund', P, {{ ticket = {ticket} }})")
    check(e("P.money()") == 30, "a refund gives the fare back, from the ticket office")
    lua.execute(f"fire('OnClientCommand', 'MapToMapBus', 'refund', P, {{ ticket = {ticket} }})")
    check(e("P.money()") == 30, "and only once")
    close = True
    cmd, why, left = ride(51740, 47543, 20)
    check(cmd == "denied" and why == "IGUI_MapToMapBus_NoFare" and left == 20, "short of the fare: denied, nothing taken")
    cmd, _, left = ride(51740, 47543, 5, bundles=1)
    check(cmd == "depart" and left == 79 and e("P.bundles()") == 0,
          "5 bills and a $100 bundle pay 26: the bundle is opened, 79 in bills back")
    cmd, why, _ = ride(51000, 47000, 15)
    check(cmd == "denied" and why == "IGUI_MapToMapBus_TooFar", "away from the stop: denied")
    cmd, why, _ = ride(51740, 47543, 15, to="ky_rosewood")
    check(cmd == "denied" and why == "IGUI_MapToMapBus_NoRoute", "Megabust doesn't serve Rosewood")
    cmd, why, _ = ride(51740, 47543, 15, to="tv_north", line="Megabust")
    check(cmd == "denied" and why == "IGUI_MapToMapBus_NoRoute", "Megabust doesn't run within a map")
    lua.execute("setClock(9, 6, 10)")
    check(e("MapToMapBus.isBoarding('Megabust')") is True and e("MapToMapBus.isBoarding('SlowHound')") is True,
          "both the inter-map link and the local line run daily by default")
    lua.execute("SandboxVars.MapToMapBus.LinkIntervalDays = 7")
    cmd, why, _ = ride(51740, 47543, 15)
    check(cmd == "denied" and why == "IGUI_MapToMapBus_NotHere", "links set to weekly: no bus on day 6")
    lua.execute("SandboxVars.MapToMapBus.LinkIntervalDays = nil")


KY_GROUP = "{ 'Brandenburg, KY', 'West Point, KY', 'Muldraugh, KY' }"


def test_other_worlds_need_java():
    lua, req = runtime()
    lua.execute(f"GROUPS = {{ {KY_GROUP}, {{ 'Testville' }} }}")
    load_all(lua, req)
    e = lua.eval
    lua.execute("mul = MapToMapBus.stops['ky_muldraugh']; tv = MapToMapBus.stops['tv_depot']")
    check(e("MapToMapBus.reach(tv)") is None, "without the Java side another world is out of reach")
    lua.execute("MapToMapBusJava = { check = function() return '' end, addMaps = function() return '' end }")
    check(e("MapToMapBus.reach(tv)") == "addable", "with the Java side another world is addable")
    names = sorted(str(s.name) for s in e("MapToMapBus.destinations(mul, 'Megabust')").values())
    check("Testville Depot" in names, "Megabust from Muldraugh offers Testville, a map not in the save")
    dirs = list(e("MapToMapBus.worldDirs('Testville')").values())
    check([str(d) for d in dirs] == ["Testville"], "the destination's world group is what gets mounted")
    lua.execute("isClient = function() return true end")
    check(e("MapToMapBus.reach(tv)") is None, "no adding maps in multiplayer")


def test_overlapping_maps():
    """Real USA spans Kentucky: where it is listed first, its ground is what's there."""
    lua, req = runtime()
    lua.execute(f"GROUPS = {{ {KY_GROUP}, {{ 'Testville' }} }}")
    load_all(lua, req)
    e = lua.eval
    lua.execute("""mul = MapToMapBus.stops['ky_muldraugh']; lou = MapToMapBus.stops['ky_louisville']
        MapToMapBusJava = { check = function() return '' end, addMaps = function() return '' end,
            cellMap = function(x, y) return OWNER end }""")
    check(e("MapToMapBus.stopLoaded(mul)") is True, "a cell whose owner the game can't tell yet: served as before")
    lua.execute("OWNER = 'Muldraugh, KY'")
    check(e("MapToMapBus.stopLoaded(mul)") is True, "a stop on its own map's ground is served")
    lua.execute("OWNER = 'Real USA Country'")
    check(e("MapToMapBus.stopLoaded(mul)") is True, "and that answer is kept (cells don't change hands mid-game)")
    check(e("MapToMapBus.stopLoaded(lou)") is False, "a stop on another map's ground (listed first) is not served")
    check(e("MapToMapBus.reach(lou)") is None, "nor offered: its map is in the save, so it isn't 'addable' either")
    names = [str(s.name) for s in e("MapToMapBus.destinations(mul, 'SlowHound')").values()]
    check(str(e("lou.name")) not in names, "and it drops out of the destinations")
    lua.execute("MapToMapBusJava.cellMap = function() error('boom') end")
    check(e("MapToMapBus.stopLoaded(lou)") is False, "the answer is kept even if the Java side later fails")


def test_moved_map():
    """A map moved off another world: its zones, spawn points and registered stops follow it."""
    lua, req = runtime()
    lua.execute(f"GROUPS = {{ {KY_GROUP}, {{ 'Testville' }} }}")
    load_all(lua, req)
    e = lua.eval
    lua.execute("""
        MapToMapBusJava = { check = function() return '' end,
            shiftX = function(d) if d == 'Moved Map' then return 0 end return 0 end,
            shiftY = function(d) if d == 'Moved Map' then return 56064 end return 0 end }
        FILES['media/maps/Moved Map/objects.lua'] = [[objects = {
            { name = 'Town', type = 'TownZone', x = 100, y = 200, z = 0, width = 10, height = 10 },
            { name = 'Lot', type = 'ParkingStall', z = 0, geometry = 'polygon', points = { 1, 2, 3, 4 } } }]]
        FILES['media/maps/Moved Map/spawnpoints.lua'] = [[function SpawnPoints() return {
            unemployed = { { posX = 500, posY = 600, posZ = 0 }, { worldX = 2, worldY = 3, posX = 10, posY = 20, posZ = 0 } } } end]]
        FILES['media/maps/Testville/objects.lua'] = [[objects = { { name = 'Still', type = 'TownZone', x = 7, y = 8 } }]]
        reloadLuaFile('media/maps/Moved Map/objects.lua')
        moved = objects
        reloadLuaFile('media/maps/Testville/objects.lua')
        still = objects
        reloadLuaFile('media/maps/Moved Map/spawnpoints.lua')
        pts = SpawnPoints().unemployed""")
    check(e("moved[1].x") == 100 and e("moved[1].y") == 200 + 56064, "a moved map's zones move with it")
    check(e("moved[2].points[1]") == 1 and e("moved[2].points[2]") == 2 + 56064 and e("moved[2].points[4]") == 4 + 56064,
          "geometry zones too, point by point")
    check(e("still[1].x") == 7 and e("still[1].y") == 8, "a map that was not moved keeps its zones")
    check(e("pts[1].posX") == 500 and e("pts[1].posY") == 600 + 56064, "its spawn points move")
    lua.execute("""
        FILES['media/maps/Moved Map/roomtones.lua'] = [[objects = { { name = 'Hum', type = 'RoomTone', x = 5, y = 6, z = 0 } }]]
        reloadLuaFile('media/maps/Moved Map/roomtones.lua')
        tones = objects""")
    check(e("tones[1].x") == 5 and e("tones[1].y") == 6 + 56064, "its room tones move too")
    check(e("pts[2].worldX") is None and e("pts[2].posX") == 610 and e("pts[2].posY") == 920 + 56064,
          "old-style spawn points (300-tile cells) are made absolute and moved")
    check(e("#MapToMapBus.spawnPointsOf('media/maps/Moved Map/spawnpoints.lua')") == 2
          and e("MapToMapBus.spawnPointsOf('media/maps/Moved Map/spawnpoints.lua')[1].y") == 600 + 56064,
          "the bus's own reading of spawn points (automatic stops) sees them moved")
    lua.execute("""MapToMapBus.addStop{ id = 'moved_stop', name = 'Moved', map = 'Moved Map', x = 10, y = 20,
            booth = { x = 12, y = 22, f = 'S' } }
        st = MapToMapBus.stops['moved_stop']; mul = MapToMapBus.stops['ky_muldraugh']; mulx, muly = mul.x, mul.y
        MapToMapBus.placeStops()""")
    check(e("st.x") == 10 and e("st.y") == 20 + 56064, "a registered stop follows its moved map")
    check(e("st.boothAt.x") == 12 and e("st.boothAt.y") == 22 + 56064, "and so does its booth spot")
    check(e("mul.x == mulx and mul.y == muly"), "stops of maps that were not moved stay put")
    lua.execute("MapToMapBus.placeStops()")
    check(e("st.y") == 20 + 56064 and e("st.boothAt.y") == 22 + 56064, "placing again moves nothing twice")
    lua.execute("MapToMapBusJava.shiftY = function() return 0 end; MapToMapBus.placeStops()")
    check(e("st.y") == 20 and e("st.boothAt.y") == 22, "a later game where the map isn't moved puts them back")
    lua.execute("MapToMapBusJava = nil; MapToMapBus.placeStops()")
    check(e("st.y") == 20, "without the Java side nothing moves")


def test_town_folders_on_another_folders_ground():
    """Real USA's towns are folders of spawn points only, standing on 'Real USA Country'."""
    lua, req = runtime()
    lua.execute(f"GROUPS = {{ {KY_GROUP}, {{ 'Real USA Country', 'RUSA Spawn 13' }} }}")
    load_all(lua, req)
    e = lua.eval
    lua.execute("""LOTS = List({ 'Muldraugh, KY', 'Real USA Country' })
        MAPINFO = MAPINFO or {}
        MAPINFO['RUSA Spawn 13'] = { title = 'Oak Ridge, Tennessee', lots = { 'Real USA Country' } }
        MapToMapBus.addStop{ id = 'oak', name = 'Oak Ridge, Tennessee', map = 'RUSA Spawn 13', x = 87687, y = 44271,
            lines = { 'SlowHound', 'Trailwaze', 'Megabust' }, hub = true, auto = true }
        oak = MapToMapBus.stops.oak
        MapToMapBusJava = { check = function() return '' end, cellMap = function() return OWNER end }""")
    check(str(e("MapToMapBus.groundDir('RUSA Spawn 13')")) == "Real USA Country",
          "a town folder with no ground of its own stands on its lots= folder")
    check(e("MapToMapBus.stopLoaded(oak)") is True and str(e("MapToMapBus.reach(oak)")) == "loaded",
          "so its stop is in this world (the game lists only folders with ground of their own)")
    lua.execute("OWNER = 'Real USA Country'")
    check(e("MapToMapBus.shadowedBy(oak)") is None, "and the ground under it being that folder's is no overlap")
    lua.execute("""MapToMapBus.addStop{ id = 'oak2', name = 'Under Kentucky', map = 'RUSA Spawn 13', x = 1000, y = 1000,
            lines = { 'SlowHound' }, auto = true }
        OWNER = 'Muldraugh, KY'""")
    check(e("MapToMapBus.stopLoaded(MapToMapBus.stops.oak2)") is False,
          "one of its stops under another map's ground is still left out")


def test_ticket_office_other_world():
    lua, req = runtime()
    lua.execute(f"GROUPS = {{ {KY_GROUP}, {{ 'Testville' }} }}")
    load_all(lua, req)
    lua.execute("MapToMapBusJava = { check = function() return '' end, addMaps = function() return '' end }")
    lua.execute("setClock(9, 5, 10); SENT = {}; P = makePlayer(10624, 9885, 30)")
    lua.execute("fire('OnClientCommand', 'MapToMapBus', 'ride', P, { from = 'ky_muldraugh', to = 'tv_depot', line = 'Megabust' })")
    last = lua.eval("SENT[#SENT]")
    check(str(last.command) == "depart" and lua.eval("P.money()") == 4,
          "ride to a world not in the save departs and takes the fare")


def test_day_count_on_a_multiplayer_client():
    lua, req = runtime()
    load_all(lua, req)
    e = lua.eval
    lua.execute("setClock(9, 3, 10)")
    check(e("MapToMapBus.dayIndex()") == 3, "single player: day 3 from the game clock's start date")
    # A multiplayer client: GameTime keeps its built-in start date (2012), but the
    # sandbox settings (sent by the server) say 9 July 1993 (StartYear 1 = 1993).
    lua.execute("""START = { y = 2012, m = 7, d = 23 }
        SandboxVars.StartYear, SandboxVars.StartMonth, SandboxVars.StartDay = 1, 7, 9""")
    check(e("MapToMapBus.dayIndex()") == 3,
          f"a server's client counts days from the sandbox start date, not GameTime's 2012 ({e('MapToMapBus.dayIndex()')})")
    check(e("MapToMapBus.nextServiceDay('SlowHound') - MapToMapBus.dayIndex()") < 8,
          "so the next bus is days away, not 6985")


def test_server_moves_and_protects_riders():
    lua, req = runtime()
    load_all(lua, req)
    e = lua.eval
    lua.execute("""LOTS = List({ 'Testville', 'Muldraugh, KY' })
        isServer = function() return true end
        MOVES, SAFE, PAUSED = {}, {}, {}
        MapToMapBusJava = {
            serverTeleport = function(p, x, y, z) table.insert(MOVES, { x = x, y = y }) return true end,
            serverProtect = function(p, on) table.insert(SAFE, on) return true end,
            pauseBody = function(p, on) table.insert(PAUSED, on) end }
        setClock(9, 5, 10); SENT = {}; P = makePlayer(51740, 47543, 30)
        P.md = {}; function P:getModData() return self.md end
        function P:getUsername() return 'rider' end""")
    lua.execute("fire('OnClientCommand', 'MapToMapBus', 'protect', P, { on = true })")
    check(e("#SAFE") == 0, "no ticket: no protection")
    lua.execute("fire('OnClientCommand', 'MapToMapBus', 'ride', P, { from = 'tv_depot', to = 'ky_muldraugh', line = 'Megabust' })")
    check(str(e("SENT[#SENT].command")) == "depart", "the ride is sold")
    lua.execute("fire('OnClientCommand', 'MapToMapBus', 'protect', P, { on = true })")
    check(e("SAFE[1]") is True and e("P.md.MapToMapBusSafe") is True,
          "with a ticket the server makes the rider safe (and remembers it on the player)")
    check(e("PAUSED[1]") is True, "and pauses their body: wounds don't bleed or heal on the bus")
    lua.execute("mul = MapToMapBus.stops.ky_muldraugh")
    lua.execute("fire('OnClientCommand', 'MapToMapBus', 'move', P, { x = 1000, y = 1000, z = 0 })")
    check(e("#MOVES") == 0, "a move anywhere but the ticket's stop is refused")
    lua.execute("fire('OnClientCommand', 'MapToMapBus', 'move', P, { x = mul.x + 3, y = mul.y - 2, z = 0 })")
    check(e("#MOVES") == 1 and e("MOVES[1].x") == e("mul.x + 3"), "a move to the ticket's stop: the server teleports them")
    lua.execute("fire('OnClientCommand', 'MapToMapBus', 'protect', P, { on = false })")
    check(e("SAFE[2]") is False and e("P.md.MapToMapBusSafe") is None, "the end of the grace: back to normal")
    check(e("PAUSED[#PAUSED]") is False, "and the body runs again")
    # A rider who dropped mid-ride is let go when next seen.
    lua.execute("""P.md.MapToMapBusSafe = true
        getOnlinePlayers = function() return List({ P }) end
        fire('EveryOneMinute')""")
    check(e("SAFE[#SAFE]") is False and e("P.md.MapToMapBusSafe") is None,
          "a rider still marked safe with no ride going is made normal again")


def test_ticket_office_resists_a_modified_client():
    lua, req = runtime()
    load_all(lua, req)
    e = lua.eval
    lua.execute("""LOTS = List({ 'Testville', 'Muldraugh, KY' })
        isServer = function() return true end
        MOVES, SAFE = {}, {}
        MapToMapBusJava = {
            serverTeleport = function(p, x, y, z) table.insert(MOVES, { x = x, y = y, z = z }) return true end,
            serverProtect = function(p, on) table.insert(SAFE, on) return true end }
        function rider(money, id)
            local p = makePlayer(10624, 9885, money)
            p.md = {}; function p:getModData() return self.md end
            function p:getUsername() return 'cheat' end
            function p:getOnlineID() return id or 7 end
            return p
        end
        setClock(9, 1, 10); SENT = {}; P = rider(50)
        mul = MapToMapBus.stops.ky_muldraugh; lou = MapToMapBus.stops.ky_louisville
        function cmd(c, a) a = a or {}; fire('OnClientCommand', 'MapToMapBus', c, P, a) end
        cmd('ride', { from = 'ky_muldraugh', to = 'ky_louisville', line = 'SlowHound' })
        TICKET = SENT[#SENT].args.ticket""")
    check(str(e("SENT[#SENT].command")) == "depart", "a ticket is sold")
    paid = e("50 - P.money()")
    # A fake local-player number doesn't open a second ticket.
    lua.execute("cmd('ride', { from = 'ky_muldraugh', to = 'ky_louisville', line = 'SlowHound', playerNum = 3 })")
    check(str(e("SENT[#SENT].args.reason")) == "IGUI_MapToMapBus_AlreadyRiding", "a made-up playerNum can't open a second ticket")
    # Nonsense coordinates, other levels, and too many moves.
    lua.execute("cmd('protect', { on = true }); cmd('move', { x = 0/0, y = 0/0, z = 0 }); cmd('move', { x = 1e300, y = lou.y })")
    check(e("#MOVES") == 0, "NaN or huge coordinates are refused")
    lua.execute("cmd('move', { x = lou.x + 2, y = lou.y + 2, z = 7 })")
    check(e("#MOVES") == 1 and e("MOVES[1].z") == e("lou.z"), "a move always lands at the stop's own level, whatever z is sent")
    lua.execute("cmd('move', { x = lou.x, y = lou.y }); cmd('move', { x = lou.x, y = lou.y }); cmd('move', { x = lou.x, y = lou.y })")
    check(e("#MOVES") == 3, "at most three moves per ticket")
    # No refund once the rider has arrived; and the refund ends the protection.
    lua.execute("cmd('refund', { ticket = TICKET })")
    check(e("50 - P.money()") == paid, "no refund after the rider got there")
    check(e("SAFE[#SAFE]") is False, "closing the ticket ends the protection, whatever the client says")
    lua.execute("cmd('protect', { on = true })")
    check(e("SAFE[#SAFE]") is False, "no protection without an open ticket")
    # A rider who dropped mid-ride: the old ticket is settled (refunded, never arrived).
    lua.execute("""cmd('ride', { from = 'ky_muldraugh', to = 'ky_louisville', line = 'SlowHound' })
        BEFORE = P.money(); P = rider(BEFORE)
        cmd('ride', { from = 'ky_muldraugh', to = 'ky_louisville', line = 'SlowHound' })""")
    check(str(e("SENT[#SENT].command")) == "depart", "after a reconnect the rider can buy a ticket at once")
    check(e("P.money()") == e("BEFORE"), "and the ride they never finished is refunded")
    # A flood is ignored.
    lua.execute("for i = 1, 100 do cmd('move', { x = lou.x, y = lou.y }) end")
    check(e("#MOVES") <= 6, "a flood of commands is ignored")


def test_safe_only_while_riding():
    """Protection is for the ride: walking off the stop, or staying safe without arriving, forfeits the ticket."""
    lua, req = runtime()
    load_all(lua, req)
    e = lua.eval
    lua.execute("""LOTS = List({ 'Testville', 'Muldraugh, KY' })
        isServer = function() return true end
        NOW = 1000000; getTimestampMs = function() return NOW end
        SAFE = {}
        MapToMapBusJava = { serverTeleport = function() return true end,
            serverProtect = function(p, on) table.insert(SAFE, on) return true end }
        function rider(money, name)
            local p = makePlayer(10624, 9885, money)
            p.md = {}; function p:getModData() return self.md end
            function p:getUsername() return name end
            function p:getOnlineID() return 1 end
            return p
        end
        setClock(9, 1, 10); SENT = {}
        function cmd(P, c, a) a = a or {}; fire('OnClientCommand', 'MapToMapBus', c, P, a) end
        function ticks(n) for i = 1, n do fire('OnTick') end end
        A = rider(50, 'walker')
        cmd(A, 'ride', { from = 'ky_muldraugh', to = 'ky_louisville', line = 'SlowHound' }); cmd(A, 'protect', { on = true })
        PAID = 50 - A.money()
        A.getX = function() return 10624 + 200 end
        getOnlinePlayers = function() return List({ A }) end
        ticks(10)""")
    check(e("SAFE[#SAFE]") is False, "a rider who walks off the stop before the bus is no longer safe")
    check(str(e("SENT[#SENT].command")) == "ended", "and their client is told the ride is over")
    check(e("A.money()") == 50, "walking off at once is a change of mind: refunded")
    # Getting off over and over to stay safe for free: refunded once in ten minutes.
    lua.execute("""A.getX = function() return 10624 end
        function cycle()
            cmd(A, 'ride', { from = 'ky_muldraugh', to = 'ky_louisville', line = 'SlowHound' }); cmd(A, 'protect', { on = true })
            local tk = SENT[#SENT].args.ticket
            NOW = NOW + 40 * 1000
            cmd(A, 'refund', { ticket = tk })
            NOW = NOW + 1000
        end
        cycle(); M1 = A.money(); cycle(); M2 = A.money()""")
    check(e("M1") == 50, "a refund after being kept safe a while: the first one is paid")
    check(e("M2") == 50 - e("PAID"), "the next one within ten minutes keeps the fare")
    lua.execute("""B = rider(50, 'sitter')
        cmd(B, 'ride', { from = 'ky_muldraugh', to = 'ky_louisville', line = 'SlowHound' }); cmd(B, 'protect', { on = true })
        NOW = NOW + 20 * 60 * 1000; ticks(10)""")
    check(e("SAFE[#SAFE]") is False, "staying safe at the stop without ever arriving ends")
    # Arrived and never said so: the ticket ends after the hold, and protection can't be asked for again.
    lua.execute("""C = rider(50, 'lingerer'); lou = MapToMapBus.stops.ky_louisville
        getOnlinePlayers = function() return List({ C }) end
        cmd(C, 'ride', { from = 'ky_muldraugh', to = 'ky_louisville', line = 'SlowHound' }); cmd(C, 'protect', { on = true })
        NOW = NOW + 2000; cmd(C, 'move', { x = lou.x, y = lou.y })
        C.getX = function() return lou.x end; C.getY = function() return lou.y end
        getCell = function() return { getZombieList = function() return List({}) end } end
        NOW = NOW + 10 * 60 * 1000; ticks(10); NOW = NOW + 1000; cmd(C, 'protect', { on = true })""")
    check(e("SAFE[#SAFE]") is False, "after arriving and the hold, protection ends and can't be turned back on")


def test_shared_departure_on_a_server():
    lua, req = runtime()
    load_all(lua, req)
    e = lua.eval
    lua.execute("""LOTS = List({ 'Testville', 'Muldraugh, KY' })
        isServer = function() return true end
        NOW = 1000000; getTimestampMs = function() return NOW end
        local function rider(name, id)
            local p = makePlayer(10624, 9885, 50); p.x, p.y = 10624, 9885
            function p:getX() return self.x end
            function p:getY() return self.y end
            p.md = {}; function p:getModData() return self.md end
            function p:getUsername() return name end
            function p:getOnlineID() return id end
            return p
        end
        P, Q, R = rider('first', 1), rider('second', 2), rider('third', 3)
        getOnlinePlayers = function() return List({ P, Q, R }) end
        function to(p, c, a) fire('OnClientCommand', 'MapToMapBus', c, p, a or {}) end
        function sentTo(cmdName) local out = {} for _, s in ipairs(SENT) do if s.command == cmdName then table.insert(out, s) end end return out end
        setClock(9, 1, 10); SENT = {}
        to(P, 'ride', { from = 'ky_muldraugh', to = 'ky_louisville', line = 'SlowHound' })""")
    check(e("#sentTo('boarding')") == 1 and e("#sentTo('depart')") == 0,
          "with others online a paid rider boards and waits; the bus doesn't leave at once")
    check(e("sentTo('boarding')[1].args.leaveIn") == 120, "for the sandbox Boarding wait (2 minutes by default)")
    check(e("P.money()") < 50, "the fare is taken when they board")
    check(str(e("MapToMapBus.departingLine('ky_muldraugh')")) == "SlowHound", "the waiting bus stays parked at its stop")
    lua.execute("""NOW = NOW + 30000; setClock(9, 1, 13)
        to(Q, 'ride', { from = 'ky_muldraugh', to = 'ky_westpoint', line = 'SlowHound' })""")
    check(e("#sentTo('boarding')") == 2 and e("sentTo('boarding')[2].args.leaveIn") == 90,
          "a second rider joins the same bus (even past its timetable window) and leaves with it, in 90 s")
    lua.execute("""to(R, 'ride', { from = 'ky_muldraugh', to = 'ky_louisville', line = 'SlowHound' })
        to(R, 'refund', { ticket = sentTo('boarding')[3].args.ticket })""")
    check(e("R.money()") == 50, "a rider who gets off before it leaves is refunded in full")
    lua.execute("NOW = NOW + 60000; for i = 1, 60 do fire('OnTick') end")
    check(e("#sentTo('depart')") == 0, "not before its time")
    lua.execute("NOW = NOW + 31000; for i = 1, 60 do fire('OnTick') end")
    departs = e("sentTo('depart')")
    check(len(departs) == 2, "when the wait is over everyone still aboard leaves together (not the one who got off)")
    check(e("MapToMapBus.departingLine('ky_muldraugh')") is None, "and the bus is no longer held at the stop")
    lua.execute("for i = 1, 60 do fire('OnTick') end")
    check(e("#sentTo('depart')") == 2, "each rider is sent off once")


def test_last_rider_off_keeps_the_bus():
    lua, req = runtime()
    load_all(lua, req)
    e = lua.eval
    lua.execute("""LOTS = List({ 'Testville', 'Muldraugh, KY' })
        isServer = function() return true end
        NOW = 1000000; getTimestampMs = function() return NOW end
        P = makePlayer(10624, 9885, 50); function P:getUsername() return 'one' end; function P:getOnlineID() return 1 end
        Q = makePlayer(10624, 9885, 50); function Q:getUsername() return 'two' end; function Q:getOnlineID() return 2 end
        getOnlinePlayers = function() return List({ P, Q }) end
        function count(c) local n = 0 for _, s in ipairs(SENT) do if s.command == c then n = n + 1 end end return n end
        setClock(9, 1, 10); SENT = {}
        fire('OnClientCommand', 'MapToMapBus', 'ride', P, { from = 'ky_muldraugh', to = 'ky_louisville', line = 'SlowHound' })
        for _, s in ipairs(SENT) do if s.command == 'boarding' then TICKET = s.args.ticket end end
        NOW = NOW + 20000
        fire('OnClientCommand', 'MapToMapBus', 'refund', P, { ticket = TICKET })""")
    check(e("P.money()") == 50 and e("MapToMapBus.departingLine('ky_muldraugh')") is None,
          "the only rider gets off: refunded, and the countdown is off")
    lua.execute("NOW = NOW + 200000; for i = 1, 60 do fire('OnTick') end")
    check(e("count('depart')") == 0, "the bus doesn't leave; it keeps to its normal day at the stop")
    check(e("MapToMapBus.isBoarding('SlowHound')") is True, "and still takes riders while its window is open")
    # Someone who drops out of the game while waiting aboard counts as getting off.
    lua.execute("""SENT = {}
        fire('OnClientCommand', 'MapToMapBus', 'ride', P, { from = 'ky_muldraugh', to = 'ky_louisville', line = 'SlowHound' })
        getOnlinePlayers = function() return List({ Q }) end
        fire('EveryOneMinute')""")
    check(e("MapToMapBus.departingLine('ky_muldraugh')") is None, "a rider who left the game while aboard doesn't hold the bus")


def test_alone_on_a_server_leaves_at_once():
    lua, req = runtime()
    load_all(lua, req)
    e = lua.eval
    lua.execute("""LOTS = List({ 'Testville', 'Muldraugh, KY' })
        isServer = function() return true end
        NOW = 1000000; getTimestampMs = function() return NOW end
        P = makePlayer(10624, 9885, 50)
        function P:getUsername() return 'solo' end
        function P:getOnlineID() return 1 end
        getOnlinePlayers = function() return List({ P }) end
        setClock(9, 1, 10); SENT = {}
        fire('OnClientCommand', 'MapToMapBus', 'ride', P, { from = 'ky_muldraugh', to = 'ky_louisville', line = 'SlowHound' })""")
    check(str(e("SENT[#SENT].command")) == "depart", "alone on the server the bus leaves at once")


def test_arrival_on_a_dedicated_server():
    lua, req = runtime()
    load_all(lua, req)
    e = lua.eval
    lua.execute("""LOTS = List({ 'Testville', 'Muldraugh, KY' })
        isServer = function() return true end
        NOW = 1000000; getTimestampMs = function() return NOW end
        MOVES, SAFE, GONE = {}, {}, {}
        MapToMapBusJava = {
            serverTeleport = function(p, x, y, z) P.x, P.y = x, y; table.insert(MOVES, { x = x, y = y }) return true end,
            serverProtect = function(p, on) table.insert(SAFE, on) return true end,
            serverRemoveZombie = function(z) z.gone = true; table.insert(GONE, z) return true end }
        P = makePlayer(10624, 9885, 50); P.x, P.y = 10624, 9885
        function P:getX() return self.x end
        function P:getY() return self.y end
        P.md = {}; function P:getModData() return self.md end
        function P:getUsername() return 'rider' end
        function P:getOnlineID() return 3 end
        -- As on a dedicated server: a connected player's object says it isn't "in the world".
        function P:isExistInTheWorld() return false end
        getOnlinePlayers = function() return List({ P }) end
        function zombie(x, y)
            local z = { x = x, y = y }
            function z:getX() return self.x end
            function z:getY() return self.y end
            function z:isDead() return false end
            function z:setTarget() end
            function z:isUseless() return self.useless or false end
            function z:setUseless(v) self.useless = v end
            return z
        end
        lou = MapToMapBus.stops.ky_louisville
        NEAR, MID, FAR = zombie(lou.x + 3, lou.y), zombie(lou.x + 12, lou.y), zombie(lou.x + 40, lou.y)
        getCell = function() return { getZombieList = function() return List({ NEAR, MID, FAR }) end } end
        function cmd(c, a) fire('OnClientCommand', 'MapToMapBus', c, P, a or {}) end
        setClock(9, 1, 10); SENT = {}
        cmd('ride', { from = 'ky_muldraugh', to = 'ky_louisville', line = 'SlowHound' })
        cmd('protect', { on = true })
        for i = 1, 60 do fire('OnTick') end""")
    check(e("SAFE[#SAFE]") is True, "a rider stays safe through the ride on a dedicated server (not dropped after half a second)")
    lua.execute("fire('EveryOneMinute')")
    check(e("SAFE[#SAFE]") is True and e("P.md.MapToMapBusSafe") is True, "and the once-a-minute check leaves a connected rider alone")
    lua.execute("""cmd('move', { x = lou.x, y = lou.y, z = 0 })
        for i = 1, 20 do fire('OnTick') end""")
    check(e("NEAR.gone") is True, "on arrival a zombie right by the stop is cleared away")
    check(not e("MID.gone") and e("MID.useless") is True, "one a little further off is calmed, not removed")
    check(not e("FAR.gone") and not e("FAR.useless"), "one far away is left alone")
    lua.execute("""NOW = NOW + 40000; NEAR2 = zombie(lou.x + 2, lou.y)
        getCell = function() return { getZombieList = function() return List({ NEAR2, MID, FAR }) end } end
        for i = 1, 20 do fire('OnTick') end""")
    check(e("NEAR2.gone") is True,
          "while the rider is still behind the ride screen (a slow stop to load), the stop is kept clear, however long")
    lua.execute("""cmd('landed', {}); NOW = NOW + 11000; NEAR3 = zombie(lou.x + 2, lou.y)
        getCell = function() return { getZombieList = function() return List({ NEAR3, MID, FAR }) end } end
        for i = 1, 20 do fire('OnTick') end""")
    check(not e("NEAR3.gone") and e("NEAR3.useless") is True, "10 s after they step off nothing more is removed, only calmed")
    lua.execute("cmd('done', { ticket = SENT[#SENT].args.ticket })")
    check(e("SAFE[#SAFE]") is False and not e("MID.useless"), "when the ride ends the rider is normal again and the zombies are let go")
    # A rider who really left: released at the minute check.
    lua.execute("""cmd('ride', { from = 'ky_louisville', to = 'ky_muldraugh', line = 'SlowHound' })
        cmd('protect', { on = true }); cmd('move', { x = MapToMapBus.stops.ky_muldraugh.x, y = MapToMapBus.stops.ky_muldraugh.y })
        MID.x, MID.y = P.x + 12, P.y; MID.useless = false
        for i = 1, 20 do fire('OnTick') end
        getOnlinePlayers = function() return List({}) end
        fire('EveryOneMinute')""")
    check(not e("MID.useless"), "a rider who left the server mid-ride: their calmed zombies are let go")


def test_auto_stops_for_unloaded_world():
    lua, req = runtime()
    lua.execute(f"GROUPS = {{ {KY_GROUP}, {{ 'Otherton Map' }} }}")
    lua.execute("MAPINFO['Otherton Map'] = { title = 'Otherton', zoomX = 30000, zoomY = 1000 }")
    load_all(lua, req)
    lua.execute("MapToMapBus.ensureAutoStops()")
    s = lua.eval("MapToMapBus.stops['auto:Otherton Map']")
    check(s is not None and str(s.name) == "Otherton", "a world not in the save still gets its automatic stop")
    check(lua.eval("MapToMapBus.stops['auto:West Point, KY']") is None,
          "no automatic stops in a world that has its own (Kentucky)")


def test_zone_import():
    lua = lua51.LuaRuntime(unpack_returned_tuples=True)
    lua.execute(r"""
        CALLS = {}
        local function rec(kind) return function(...) table.insert(CALLS, kind) return kind == 'vehicles' and {} or nil end end
        local world = { registerZone = rec('zone'), registerVehiclesZone = function(_, ...) table.insert(CALLS, 'vehicles') return {} end,
                        registerAnimalZone = rec('animal'), checkVehiclesZones = function() end,
                        getMetaGrid = function() return { registerGeometryZone = rec('geometry'), registerWorldGenZone = rec('worldgen'), registerAnimalZone = rec('animal') } end }
        world.registerZone = function(_, ...) table.insert(CALLS, 'zone') end
        world.registerAnimalZone = nil  -- IsoWorld has none: animal zones go on the meta grid
        function getWorld() return world end
        function fileExists(f) return f == 'media/maps/Testville/objects.lua' end
        function reloadLuaFile(f)
            objects = {
                { type = 'TownZone', x = 0, y = 0, z = 0, width = 300, height = 300 },
                { type = 'ParkingStall', x = 5, y = 5, z = 0, width = 3, height = 5 },
                { type = 'Animal', x = 9, y = 9, z = 0, width = 4, height = 4, properties = {} },
                { type = 'Region', name = 'Downtown', x = 0, y = 0, z = 0, width = 50, height = 50 },
                { type = 'Mannequin', x = 1, y = 1, z = 0, width = 1, height = 1 },
                { type = 'Nav', x = 0, y = 0, z = 0, width = 9, height = 9 },
            }
        end
        table.wipe = function(t) for k in pairs(t) do t[k] = nil end end
    """)
    lua.execute((LUA / "server" / "MapToMapBus" / "MapToMapBus_Zones.lua").read_text(encoding="utf-8"))
    lua.execute("MapToMapBus_ImportZones('Testville')")
    calls = sorted(str(c) for c in lua.eval("CALLS").values())
    check(calls == ["animal", "vehicles", "zone"],
          "zone import re-adds parking, animal and region zones; skips town, nav and mannequin")


def test_trip_hours():
    lua, req = runtime()
    load_all(lua, req, "{ TravelHours = 5 }")
    e = lua.eval
    lua.execute("mul = MapToMapBus.stops['ky_muldraugh']; wp = MapToMapBus.stops['ky_westpoint']; tv = MapToMapBus.stops['tv_depot']")
    lua.execute("sq = { map = 'Springfield, Missouri', x = 51740, y = 47543, lat = 37.2089, lon = -93.2924 }")
    km = e("MapToMapBus.distanceKm(mul, sq)")
    check(600 < km < 700, f"Muldraugh to Springfield's Square is {km:.0f} km by great circle")
    h = e("MapToMapBus.tripHours(mul, sq)")
    check(abs(h - (km / (45 / 0.621371) + 0.5)) < 1e-6, f"at 45 mph plus half an hour of stops that is {h:.1f} h")
    check(e("MapToMapBus.tripHours(tv, mul)") == 5, "no coordinates on one side: the sandbox ride length")
    lua.execute("a = { map = 'M', x = 0, y = 0 }; b = { map = 'M', x = 3000, y = 4000 }")
    check(abs(e("MapToMapBus.distanceKm(a, b)") - 5) < 1e-9, "same map without coordinates: a tile is a metre")
    lua.execute("SandboxVars.MapToMapBus.BusSpeedMph = 60")
    check(abs(e("MapToMapBus.tripHours(mul, sq)") - (km / (60 / 0.621371) + 0.5)) < 1e-6, "the bus speed option (mph) changes the trip")


def test_auto_stops_on_a_dedicated_server():
    """A dedicated server's map groups list only vanilla; the save's own map list has the rest."""
    lua, req = runtime()
    lua.execute(f"GROUPS = {{ {KY_GROUP} }}")
    lua.execute(r"""
        FILES['media/maps/RUSA Spawn 13/spawnpoints.lua'] = [[
            function SpawnPoints() return { unemployed = { { posX = 87687, posY = 44271, posZ = 0 } } } end ]]
        MAPINFO['RUSA Spawn 13'] = { title = 'Oak Ridge, Tennessee', lots = { 'Real USA Country' } }
        MAPINFO['Real USA Country'] = { title = 'Real USA' }
        WORLDMAP = ''
        function getWorld() return { getMap = function() return WORLDMAP end } end
    """)
    load_all(lua, req)
    e = lua.eval
    lua.execute("MapToMapBus.ensureAutoStops()")
    check(e("MapToMapBus.stops['auto:RUSA Spawn 13:Oak Ridge, Tennessee']") is None,
          "before the save's map list can be read no automatic stops are made (not from half the picture)")
    lua.execute("""WORLDMAP = 'Springfield, Missouri;Muldraugh, KY;Real USA Country;RUSA Spawn 13'
        LOTS = List({ 'Muldraugh, KY', 'Real USA Country' })
        MapToMapBus.ensureAutoStops()""")
    oak = e("MapToMapBus.stops['auto:RUSA Spawn 13:Oak Ridge, Tennessee']")
    check(oak is not None and str(oak.map) == "RUSA Spawn 13",
          "a map in the save but not in the map groups gets its automatic stops (Real USA on a server)")
    check(e("MapToMapBus.worlds().byDir['RUSA Spawn 13'] == MapToMapBus.worlds().byDir['Real USA Country']") is True,
          "a folder and the folder whose ground it borrows (lots=) are one world")
    check(e("MapToMapBus.worlds().byDir['West Point, KY'] == MapToMapBus.worlds().byDir['Muldraugh, KY']") is True,
          "vanilla's towns stay in Kentucky's world (which has its own stops)")
    check(e("MapToMapBus.stopLoaded(MapToMapBus.stops['auto:RUSA Spawn 13:Oak Ridge, Tennessee'])") is True,
          "and the stop is in this world")


def test_self_test():
    """The self-test's world checks: stops and spawn points on their own map's ground; client and server agree."""
    lua, req = runtime()
    lua.execute(f"GROUPS = {{ {KY_GROUP} }}")
    lua.execute(r"""
        FILES['media/maps/RUSA Spawn 13/spawnpoints.lua'] = [[
            function SpawnPoints() return { unemployed = { { posX = 87687, posY = 100271, posZ = 0 } } } end ]]
        MAPINFO['RUSA Spawn 13'] = { title = 'Oak Ridge, Tennessee', lots = { 'Real USA Country' } }
        MAPINFO['Real USA Country'] = { title = 'Real USA' }
        WORLDMAP = 'Muldraugh, KY;Real USA Country;RUSA Spawn 13'
        function getWorld() return { getMap = function() return WORLDMAP end } end
        SWITCH = false
        function getFileReader(name) if SWITCH and name == 'MapToMapBus_selftest.txt' then return { close = function() end } end end
        WRITTEN = {}
        function getFileWriter(name) return { write = function(_, l) table.insert(WRITTEN, l) end, close = function() end } end
    """)
    load_all(lua, req)
    req("MapToMapBus/MapToMapBus_SelfTest")
    e = lua.eval
    # As on a server: the town folder is in the map list itself, its ground is the country folder's.
    lua.execute(r"""LOTS = List({ 'Muldraugh, KY', 'Real USA Country', 'RUSA Spawn 13' })
        MapToMapBusJava = { check = function() return '' end,
            cellMap = function(x, y) if y > 56064 then return 'Real USA Country' end return 'Muldraugh, KY' end,
            shifts = function() return 'Real USA Country\t0\t56064' end,
            selfTestCells = function() return 'PASS cells: fake' end, selfTestZones = function() return 'SKIP zones: fake' end }
        T = MapToMapBus.selfTest""")
    check(e("T.enabled()") is False, "off without the switch file")
    lua.execute("SWITCH = true")
    check(e("T.enabled()") is True, "on with it")
    lua.execute("T.reset(); T.runWorldChecks(); res, P, F = T.results()")
    lines = [str(l) for l in e("res").values()]
    check(e("F") == 0, "a placed world passes: " + "; ".join(l for l in lines if l.startswith("FAIL")))
    check(any(l.startswith("PASS stops: all") for l in lines), "every stop stands on its own map's ground")
    check(any(l.startswith("PASS stops:") and "are served" in l for l in lines),
          "and every one is served: a listed town folder on its country folder's ground isn't 'shadowed'")
    check(any(l.startswith("PASS stops: world") and "Real USA" in l for l in lines), "the moved world has stops")
    check(any(l.startswith("PASS spawns:") for l in lines), "spawn points land on their own map")
    check(any(l == "PASS cells: fake" for l in lines), "the Java checks' lines are included")
    # A stop left where its map used to be.
    lua.execute("""MapToMapBus.stops['ky_muldraugh'].authorY = 70000
        T.reset(); T.checkStops(); res, P, F = T.results()""")
    lines = [str(l) for l in e("res").values()]
    check(any(l.startswith("FAIL stops:") and "ky_muldraugh" in l and "Real USA Country" in l for l in lines),
          "a stop on another map's ground fails, naming it")
    # Client and server agreement.
    lua.execute(r"""SENTBACK = nil
        function sendServerCommand(p, mod, cmd, args) SENTBACK = args.line end
        T.onClientCommand('MapToMapBusSelfTest', 'shifts', { getUsername = function() return 'p' end }, { shifts = 'Real USA Country\t0\t56064' })""")
    check(str(e("SENTBACK")).startswith("PASS agree"), "same placement on both sides passes")
    lua.execute("""T.onClientCommand('MapToMapBusSelfTest', 'shifts', { getUsername = function() return 'p' end }, { shifts = '' })""")
    check(str(e("SENTBACK")).startswith("FAIL agree"), "a client that moved nothing fails")
    lua.execute("T.reset(); T.add('PASS a'); T.add('FAIL b'); T.finish()")
    check(str(e("WRITTEN[#WRITTEN]")).strip() == "DONE pass=1 fail=1","results are written, ending with a count")


def test_world_map_follows_the_player():
    """With several worlds, the world map and mini map are framed to the player's world and open on the player."""
    lua, req = runtime()
    lua.execute(r"""
        PX, PY = 100, 100
        PLAYER = { getX = function() return PX end, getY = function() return PY end }
        function getSpecificPlayer() return PLAYER end
        function makeAPI()
            local api = { b = { 0, 0, 1, 1 }, zoom = 18, centre = nil, sets = 0 }
            function api:getMinXInSquares() return self.b[1] end
            function api:getMinYInSquares() return self.b[2] end
            function api:getMaxXInSquares() return self.b[3] end
            function api:getMaxYInSquares() return self.b[4] end
            function api:getZoomF() return self.zoom end
            function api:setZoom(z) self.zoom = z end
            function api:setBoundsInSquares(a, b, c, d) self.b = { a, b, c, d }; self.sets = self.sets + 1; self.zoom = 12 end
            function api:centerOn(x, y) self.centre = { x, y } end
            return api
        end
        ISWorldMap = { ShowWorldMap = function(playerNum)
            if not ISWorldMap_instance then ISWorldMap_instance = { mapAPI = makeAPI(), character = PLAYER } end
        end }
        ISMiniMapInner = { prerender = function() end }
        -- Two worlds: Kentucky up north, a moved country below it.
        MapToMapBusJava = { worldBox = function(x, y)
            if y < 50000 then return '0,0,19967,16127' end
            return '0,56064,120831,133887'
        end }
    """)
    lua.globals().require = lambda name: None
    lua.execute((LUA / "client" / "MapToMapBus" / "MapToMapBus_WorldMap.lua").read_text(encoding="utf-8"))
    e = lua.eval
    lua.execute("ISWorldMap.ShowWorldMap(0); api = ISWorldMap_instance.mapAPI")
    check(e("api.b[3]") == 19967 and e("api.b[4]") == 16127, "opened in Kentucky: framed to Kentucky's world")
    check(e("api.centre[1]") == 100 and e("api.centre[2]") == 100, "and centred on the player")
    check(e("api.zoom") == 18, "keeping the zoom")
    lua.execute("api.centre = nil; PX, PY = 300, 300; ISWorldMap.ShowWorldMap(0)")
    check(e("api.centre") is None and e("api.sets") == 1, "a short walk: the map opens where it was left (as vanilla)")
    lua.execute("PX, PY = 60000, 80000; ISWorldMap.ShowWorldMap(0)")
    check(e("api.b[2]") == 56064 and e("api.b[4]") == 133887, "after a ride to the other world: framed to that world")
    check(e("api.centre[1]") == 60000 and e("api.centre[2]") == 80000, "and it opens on the player there")
    lua.execute("api.centre = nil; PX, PY = 90000, 120000; ISWorldMap.ShowWorldMap(0)")
    check(e("api.centre[1]") == 90000, "a long ride within one world: it opens on the player too")
    lua.execute("""mini = { playerNum = 0, mapAPI = makeAPI() }
        ISMiniMapInner.prerender(mini)""")
    check(e("mini.mapAPI.b[2]") == 56064, "the mini map is framed to the player's world")
    lua.execute("PX, PY = 100, 100; for i = 1, 130 do ISMiniMapInner.prerender(mini) end")
    check(e("mini.mapAPI.b[4]") == 16127 and e("mini.mapAPI.centre[2]") == 100,
          "and switches (centred on the player) after a ride, within a couple of seconds")
    lua.execute("MapToMapBusJava.worldBox = function() return '' end; ISWorldMap_instance = nil; ISWorldMap.ShowWorldMap(0)")
    check(e("ISWorldMap_instance.mapAPI.sets") == 0, "one world loaded: the game's own framing is left alone")


def test_horn_is_two_short_taps():
    """The bus horn: two short taps on a world emitter, each stopped (the game's horn sound loops)."""
    lua, req = runtime()
    load_all(lua, req)
    e = lua.eval
    lua.execute("""
        NOW = 1000
        function getTimestampMs() return NOW end
        PLAYS, STOPS, NEXT = {}, {}, 0
        EMITTER = { playSound = function(self, name) NEXT = NEXT + 1; table.insert(PLAYS, { name = name, at = NOW, id = NEXT }); return NEXT end,
                    stopSound = function(self, id) table.insert(STOPS, { id = id, at = NOW }) end }
        function getWorld() return { getFreeEmitter = function() return EMITTER end } end
        MapToMapBus.honk(10, 20, 0)
        function tickTo(t) NOW = t; fire('OnTick') end
        tickTo(1000); tickTo(1300); tickTo(1400); tickTo(1700)""")
    check(e("#PLAYS") == 2 and str(e("PLAYS[1].name")) == "VehicleHornVan", "two taps of the van horn")
    check(e("#STOPS") == 2 and e("STOPS[1].id") == e("PLAYS[1].id") and e("STOPS[2].id") == e("PLAYS[2].id"),
          "each one stopped (the sound would loop like a held horn)")
    check(e("STOPS[1].at - PLAYS[1].at") <= 400 and e("PLAYS[2].at") > e("STOPS[1].at"), "short, with a gap: beep beep")
    lua.execute("""PLAYS, STOPS = {}, {}; MapToMapBus.honk(1, 1, 0); tickTo(5000)""")
    check(e("#PLAYS") == 2 and e("#STOPS") == 2 and e("STOPS[1].at") >= e("PLAYS[1].at"),
          "after a long hitch every step still runs, each tap started before it's stopped")


def test_spawn_region_stops():
    lua, req = runtime()
    lua.execute("GROUPS = { { 'Muldraugh, KY' }, { 'Otherton Map' }, { 'Oldtown' }, { 'Bareland' } }")
    lua.execute(r"""
        SpawnRegions = function() return "the game's own" end
        SpawnPoints = 'untouched'
        -- a map mod with spawnregions.lua and two regions
        FILES['media/maps/Otherton Map/spawnregions.lua'] = [[
            function SpawnRegions() return {
                { name = 'Otherton', file = 'media/maps/Otherton Map/spawn_a.lua' },
                { name = 'Little Otherton', file = 'media/maps/Otherton Map/spawn_b.lua' },
            } end ]]
        FILES['media/maps/Otherton Map/spawn_a.lua'] = [[
            function SpawnPoints() return {
                unemployed = { { posX = 100, posY = 100, posZ = 0 }, { posX = 110, posY = 104, posZ = 0 }, { posX = 900, posY = 900, posZ = 0 } },
                chef = { { posX = 104, posY = 102, posZ = 0 } },
            } end ]]
        FILES['media/maps/Otherton Map/spawn_b.lua'] = [[
            function SpawnPoints() return { unemployed = { { posX = 5000, posY = 6000, posZ = 0 } } } end ]]
        -- a vanilla-style town folder: its own spawnpoints.lua, old-style cells
        FILES['media/maps/Oldtown/spawnpoints.lua'] = [[
            function SpawnPoints() return { unemployed = { { worldX = 2, worldY = 3, posX = 10, posY = 20, posZ = 0 } } } end ]]
        MAPINFO['Oldtown'] = { title = 'Old Town, KY' }
        -- no spawn data at all: map centre
        MAPINFO['Bareland'] = { title = 'Bareland', zoomX = 7000, zoomY = 8000 }
    """)
    load_all(lua, req)
    lua.execute("MapToMapBus.ensureAutoStops()")
    st = lambda i: lua.eval(f"MapToMapBus.stops[{i!r}]")
    a = st("auto:Otherton Map:Otherton")
    check(a is not None and str(a.name) == "Otherton" and (a.x, a.y) == (104, 102),
          "spawnregions.lua: a stop per region, at its most central spawn point")
    b = st("auto:Otherton Map:Little Otherton")
    check(b is not None and (b.x, b.y) == (5000, 6000) and str(b.map) == "Otherton Map", "second region gets its own stop")
    o = st("auto:Oldtown:Old Town, KY")
    check(o is not None and (o.x, o.y) == (610, 920), "town folder with spawnpoints.lua: one stop, map.info title, old-style cells")
    c = st("auto:Bareland")
    check(c is not None and (c.x, c.y) == (7000, 8000), "no spawn data: one stop at the map.info centre")
    check(st("auto:Otherton Map") is None, "no map-centre stop where spawn regions exist")
    check(str(lua.eval("SpawnRegions()")) == "the game's own" and str(lua.eval("SpawnPoints")) == "untouched",
          "the global SpawnRegions and SpawnPoints are left as they were")
    check(lua.eval("MapToMapBus.stops['auto:Muldraugh, KY']") is None, "Kentucky has its own stops, so none are added")


def test_sweep_fixes():
    lua, req = runtime()
    load_all(lua, req, "{ FirstDay = 365, TrailwazeOffset = 89 }")
    e = lua.eval
    lua.execute("setClock(9, 3, 10)")
    check(e("MapToMapBus.nextServiceDay('Trailwaze')") == 454,
          "a line that first calls on day 454 is found (FirstDay 365 + shift 89)")
    lua.execute("MapToMapBus.addLine{ id = 'ModLine', name = 'Mod Line' }")
    check(str(e("MapToMapBus.lines.ModLine.motto")) == "", "a line added without a motto gets an empty one")
    lua.execute("setClock(9, 1, 10); MapToMapBus.lines.Trailwaze = nil")
    lua.execute("SandboxVars.MapToMapBus.SlowHound = false")
    ok, why = e("MapToMapBus.canRide(MapToMapBus.stops['ky_muldraugh'], MapToMapBus.stops['ky_westpoint'], 'SlowHound')")
    check(not ok and str(why) == "IGUI_MapToMapBus_Off", "a switched-off line says so, not 'the bus has gone'")
    lua.execute("SandboxVars.MapToMapBus.SlowHound = true")
    ok, why = e("MapToMapBus.canRide(MapToMapBus.stops['tv_depot'], MapToMapBus.stops['ky_muldraugh'], 'Megabust')")
    check(not ok and str(why) == "IGUI_MapToMapBus_NoRoute", "no departing from a stop on a map that isn't loaded")
    check(e("MapToMapBus.civilDays(1993, 3, 1) - MapToMapBus.civilDays(1993, 2, 28)") == 1, "calendar days across February")
    check(e("MapToMapBus.civilDays(1996, 3, 1) - MapToMapBus.civilDays(1996, 2, 28)") == 2, "and across a leap day")


def test_auto_stop_lines_are_copies():
    lua, req = runtime()
    lua.execute("GROUPS = { { 'Muldraugh, KY' }, { 'Bareland' } }")
    lua.execute("MAPINFO['Bareland'] = { title = 'Bareland', zoomX = 7000, zoomY = 8000 }")
    load_all(lua, req)
    lua.execute("MapToMapBus.ensureAutoStops(); table.insert(MapToMapBus.stops['auto:Bareland'].lines, 'Extra')")
    check(len(list(lua.eval("MapToMapBus.lineOrder").values())) == 4, "changing an automatic stop's lines leaves the line order alone")


def test_zone_import_live_and_globals():
    lua = lua51.LuaRuntime(unpack_returned_tuples=True)
    lua.execute(r"""
        CALLS = {}
        local world = {}
        for _, m in ipairs({ 'registerZone', 'registerAnimalZone', 'registerMannequinZone', 'registerRoomTone',
                             'registerSpawnOrigin', 'registerWaterFlow', 'registerWaterZone', 'checkVehiclesZones' }) do
            world[m] = function(_, ...) if m ~= 'checkVehiclesZones' then table.insert(CALLS, m) end end
        end
        world.registerVehiclesZone = function() table.insert(CALLS, 'registerVehiclesZone') return {} end
        world.getMetaGrid = function() return { registerGeometryZone = function() end, registerWorldGenZone = function() end } end
        function getWorld() return world end
        Basements = { getAPIv1 = function() return { registerBasementSpawnLocation = function() table.insert(CALLS, 'basement') end } end }
        objects = 'theirs'
        regions = 'also theirs'
        FILES = {
            ['media/maps/T/objects.lua'] = [[ objects = {
                { type = 'ParkingStall', x = 5, y = 5, z = 0, width = 3, height = 5 },
                { type = 'Mannequin', x = 1, y = 1, z = 0, width = 1, height = 1, properties = {} },
                { type = 'WaterZone', x = 1, y = 1, z = 0, width = 2, height = 2, properties = { WaterGround = true, WaterShore = false } },
                { type = 'Basement', x = 1, y = 1, z = 0, width = 2, height = 2 },
                { type = 'TownZone', x = 0, y = 0, z = 0, width = 300, height = 300 },
            } ]],
            ['media/maps/T/regions.lua'] = [[ this is not lua ]],
        }
        function fileExists(f) return FILES[f] ~= nil end
        function reloadLuaFile(f) local fn = assert(loadstring(FILES[f])); fn() end
    """)
    lua.execute((LUA / "server" / "MapToMapBus" / "MapToMapBus_Zones.lua").read_text(encoding="utf-8"))
    lua.execute("MapToMapBus_ImportZones('T', false)")
    calls = sorted(str(c) for c in lua.eval("CALLS").values())
    check(calls == ["registerVehiclesZone"], "after a load: only the saved kinds (parking), not the every-load kinds")
    lua.execute("CALLS = {}; MapToMapBus_ImportZones('T', true)")
    calls = sorted(str(c) for c in lua.eval("CALLS").values())
    check(calls == ["basement", "registerMannequinZone", "registerVehiclesZone", "registerWaterZone"],
          "live mount: mannequins, water and basements too; still no biome zones")
    check(str(lua.eval("objects")) == "theirs" and str(lua.eval("regions")) == "also theirs",
          "the objects and regions globals are put back")



def test_auto_stop_routes():
    lua, req = runtime()
    lua.execute("""GROUPS = { { 'Muldraugh, KY' }, { 'Bigmap' } }
        MAPINFO['Bigmap'] = { title = 'Bigmap' }
        FILES['media/maps/Bigmap/spawnregions.lua'] = [[ function SpawnRegions() return {
            { name = 'Smallton', file = 'media/maps/Bigmap/a.lua' },
            { name = 'Big City', file = 'media/maps/Bigmap/b.lua' },
            { name = 'Midburg', file = 'media/maps/Bigmap/c.lua' },
            { name = 'Hamlet', file = 'media/maps/Bigmap/d.lua' } } end ]]
        local function pts(n, x)
            local t = {}
            for i = 1, n do t[i] = string.format('{ posX = %d, posY = 1000, posZ = 0 }', x + i) end
            return 'function SpawnPoints() return { unemployed = { ' .. table.concat(t, ', ') .. ' } } end'
        end
        FILES['media/maps/Bigmap/a.lua'] = pts(2, 1000)
        FILES['media/maps/Bigmap/b.lua'] = pts(9, 5000)
        FILES['media/maps/Bigmap/c.lua'] = pts(5, 9000)
        FILES['media/maps/Bigmap/d.lua'] = pts(1, 13000)""")
    load_all(lua, req)
    e = lua.eval
    lua.execute("MapToMapBus.ensureAutoStops()")
    st = lambda n: f"MapToMapBus.stops['auto:Bigmap:{n}']"
    check(e(st("Big City") + ".hub") is True, "the town with the most spawn points is the hub")
    check(e(st("Smallton") + ".hub") is None, "the others aren't")
    lines = {n: sorted(str(x) for x in e(f"MapToMapBus.linesAt({st(n)})").values())
             for n in ("Big City", "Smallton", "Midburg", "Hamlet")}
    check(lines["Big City"] == ["DoxsonSprint", "SlowHound", "Trailwaze"], "the hub: both local lines and the express")
    check(lines["Midburg"] == ["Megabust", "Trailwaze"], "the biggest other town is the Megabust link (and on a local line)")
    check(lines["Smallton"] == ["SlowHound"] and lines["Hamlet"] == ["SlowHound"],
          "the rest take the local lines in turn")
    check(sum(1 for v in lines.values() if "Megabust" in v) == 1, "one Megabust link town per map")


def test_dawn_to_dusk():
    lua, req = runtime()
    lua.execute("""function getClimateManager() return { getSeason = function() return {
        getDawn = function() return 5.8 end, getDusk = function() return 20.4 end } end } end""")
    load_all(lua, req, "{ DawnToDusk = true }")
    e = lua.eval
    lua.execute("_, A, W = MapToMapBus.schedule()")
    check(e("A") == 5 and e("W") == 16, "dawn to dusk: in from 05:00 (dawn 05:48) until 21:00 (dusk 20:24)")
    lua.execute("setClock(9, 1, 19.5)")
    check(e("MapToMapBus.isBoarding('SlowHound')"), "so the bus is still in at half past seven in the evening")
    lua.execute("SandboxVars.MapToMapBus.DawnToDusk = false; _, A, W = MapToMapBus.schedule()")
    check(e("A") == 9 and e("W") == 3, "off: the fixed arrival hour and wait")


def test_options():
    import json
    import re
    lua, req = runtime()
    load_all(lua, req, "{ MegabustFare = 3, DoxsonSprintFare = 25, FareCount = 7, StopHours = 2 }")
    e = lua.eval
    check(e("select(2, MapToMapBus.fare('Megabust'))") == 3 and e("select(2, MapToMapBus.fare('DoxsonSprint'))") == 25,
          "each line has its own fare")
    lua.execute("MapToMapBus.addLine{ id = 'ModLine', name = 'Mod Line' }")
    check(e("select(2, MapToMapBus.fare('ModLine'))") == 7, "a mod's line falls back to FareCount")
    lua.execute("mul, lou = MapToMapBus.stops['ky_muldraugh'], MapToMapBus.stops['ky_louisville']")
    km0 = e("MapToMapBus.distanceKm(mul, lou)")
    t = e("select(2, MapToMapBus.fare('Trailwaze', mul, lou))")
    mi0 = km0 * 0.621371
    check(t == int(3 + 0.40 * mi0 + 0.5), f"Trailwaze Muldraugh to Louisville: $3 plus 40c a mile ({mi0:.0f} miles): {t}")
    lua.execute("SandboxVars.MapToMapBus.TrailwazeFarePerMile = 0")
    check(e("select(2, MapToMapBus.fare('Trailwaze', mul, lou))") == 3, "TrailwazeFarePerMile 0: the base fare only")
    km = e("MapToMapBus.distanceKm(MapToMapBus.stops['ky_muldraugh'], MapToMapBus.stops['ky_louisville'])")
    hours = e("MapToMapBus.tripHours(MapToMapBus.stops['ky_muldraugh'], MapToMapBus.stops['ky_louisville'])")
    check(abs(hours - (km / (45 / 0.621371) + 2)) < 1e-9, "time at stops (StopHours) is added to the driving time")
    sb = (ROOT / "MapToMapBus" / "42" / "media" / "sandbox-options.txt").read_text(encoding="utf-8")
    tr = json.loads((LUA / "shared" / "Translate" / "EN" / "Sandbox.json").read_text(encoding="utf-8"))
    names = re.findall(r"option MapToMapBus[.](\w+)", sb)
    missing = [n for n in names if f"Sandbox_MapToMapBus_{n}" not in tr]
    check(not missing, f"every sandbox option has an English name {missing}")
    src = "".join(f.read_text(encoding="utf-8") for f in LUA.rglob("*.lua"))
    used = set(re.findall(r'(?:option|sv)[(]"(\w+)"', src))
    unknown = sorted(u for u in used if u not in names)
    check(not unknown, f"every option the Lua reads is a sandbox option {unknown}")


def test_news_and_timetable():
    lua, req = runtime()
    lua.execute("""STORE = {}
        ModData = { getOrCreate = function(k) STORE[k] = STORE[k] or {} return STORE[k] end, exists = function(k) return STORE[k] ~= nil end }""")
    load_all(lua, req, "{ FirstDay = 1, DoxsonSprintOffset = 2, MegabustOffset = 4, TrailwazeOffset = 6 }")
    e = lua.eval
    lua.execute("setClock(9, 1, 10); SENT = {}; fire('EveryOneMinute')")
    news = [x for x in e("SENT").values() if str(x.command) == "news"]
    check(len(news) == 1 and str(news[0].args.line) == "SlowHound" and news[0].args["until"] == 12,
          "bus news: the Slow Hound pulling in is told to everyone, with when it leaves")
    lua.execute("SENT = {}; fire('EveryOneMinute')")
    check(not [x for x in e("SENT").values() if str(x.command) == "news"], "once per visit, not every minute")
    lua.execute("SandboxVars.MapToMapBus.BusNews = false; setClock(9, 3, 10); SENT = {}; fire('EveryOneMinute')")
    check(not [x for x in e("SENT").values() if str(x.command) == "news"], "Bus news off: nothing said")
    # The timetable text, with the UI and translations mocked.
    lua.execute("""
        ISCollapsableWindow = { derive = function() return {} end }
        ISRichTextPanel = {}
        function getText(k, a, b, c) return k .. (a and (' ' .. tostring(a)) or '') .. (b and (' ' .. tostring(b)) or '') .. (c and (' ' .. tostring(c)) or '') end
        function getScriptManager() return { FindItem = function() return { getDisplayName = function() return 'Money' end } end } end
        function getNumActivePlayers() return 0 end
        HaloTextHelper = {}""")
    src = (LUA / "client" / "MapToMapBus" / "MapToMapBus_Timetable.lua").read_text(encoding="utf-8")
    lua.execute(src.replace('require "ISUI/ISCollapsableWindow"', "").replace('require "ISUI/ISRichTextPanel"', ""))
    lua.execute("setClock(9, 1, 10)")
    text = str(e("MapToMapBus.timetableText(MapToMapBus.stops['ky_louisville'])"))
    check("IGUI_MapToMapBus_TT_Hub" in text and "Doxson Sprint" in text, "Louisville's timetable says it is the hub and lists the express")
    goes = [ln for ln in text.split(" <LINE> ") if ln.startswith("IGUI_MapToMapBus_TT_GoesTo")]
    check(any("Muldraugh, KY" in g for g in goes) and not any("Ekron, KY" in g and "Muldraugh" in g for g in goes),
          "and where each local line goes from there (Slow Hound to Muldraugh; Ekron only on the Trailwaze)")
    lua.execute("fire('OnServerCommand', 'MapToMapBus', 'news', { line = 'Megabust', ['until'] = 12, stops = 4 })")
    text = str(e("MapToMapBus.timetableText(MapToMapBus.stops['ky_louisville'])"))
    check("IGUI_MapToMapBus_News Megabust 12:00 4" in text, "the latest bus news shows in the timetable")


def _load_timetable(lua, req):
    lua.execute("""
        ISCollapsableWindow = { derive = function() return {} end }
        ISRichTextPanel = {}
        function getText(k, a, b, c) return k .. (a and (' ' .. tostring(a)) or '') .. (b and (' ' .. tostring(b)) or '') .. (c and (' ' .. tostring(c)) or '') end
        function getScriptManager() return { FindItem = function() return { getDisplayName = function() return 'Money' end } end } end
        function getNumActivePlayers() return 0 end
        HaloTextHelper = {}""")
    src = (LUA / "client" / "MapToMapBus" / "MapToMapBus_Timetable.lua").read_text(encoding="utf-8")
    lua.execute(src.replace('require "ISUI/ISCollapsableWindow"', "").replace('require "ISUI/ISRichTextPanel"', ""))


def test_timetable_inactive_service():
    lua, req = runtime()
    load_all(lua, req)
    _load_timetable(lua, req)
    lua.execute("setClock(9, 1, 10)")
    timetable = "MapToMapBus.timetableText(MapToMapBus.stops.ky_louisville)"
    text = lua.eval(timetable)
    express = text.split("Doxson Sprint", 1)[1].split("<RGB:0.6,0.85,1>", 1)[0]
    check("IGUI_MapToMapBus_TT_Off" in express and "IGUI_MapToMapBus_TT_Nowhere" in express,
          "the express is inactive at a stop with no reachable express destinations")
    check("IGUI_MapToMapBus_TT_InNow" in text, "local buses with destinations are still boarding")

    lua.execute("SandboxVars.MapToMapBus.Enabled = false")
    text = lua.eval(timetable)
    check("IGUI_MapToMapBus_TT_Off" in text and "IGUI_MapToMapBus_TT_InNow" not in text,
          "the master switch clears boarding messages")
    lua.execute("setClock(9, 1, 13)")
    check("IGUI_MapToMapBus_TT_Next" not in lua.eval(timetable),
          "the master switch also clears next-bus messages after the boarding window")
    lua.execute("SandboxVars.MapToMapBus.Enabled = true")
    check("IGUI_MapToMapBus_TT_Next" in lua.eval(timetable),
          "restoring service brings back the next-bus schedule")


def test_news_requires_a_rideable_route():
    lua, req = runtime()
    lua.execute(f"GROUPS = {{ {KY_GROUP}, {{ 'Springfield, Missouri' }} }}")
    lua.execute("""
        MapToMapBusJava = { check = function() return '' end }
        local store = {}
        function getOnlinePlayers() return List({}) end
        ModData = {
            getOrCreate = function(key) store[key] = store[key] or {} return store[key] end,
            exists = function(key) return store[key] ~= nil end,
        }
        function sendServerCommand(module, command, args)
            table.insert(SENT, { module = module, command = command, args = args })
        end
    """)
    load_all(lua, req)
    e = lua.eval
    lua.execute("setClock(9, 1, 10); SandboxVars.MapToMapBus.LocalLines = false; fire('EveryOneMinute')")
    news = {str(x.args.line): x.args.stops for x in e("SENT").values() if x.command == "news"}
    check(news == {"DoxsonSprint": 1, "Megabust": 1},
          "single-player news counts the loaded origins with destinations on an addable map")

    lua.execute("function isServer() return true end; setClock(9, 2, 10); SENT = {}; fire('EveryOneMinute')")
    check(not [x for x in e("SENT").values() if x.command == "news"],
          "a Kentucky-only server skips routes without destinations and disabled local service")

    lua.execute("LOTS = List({ 'Muldraugh, KY', 'Springfield, Missouri' }); fire('EveryOneMinute')")
    news = {str(x.args.line): x.args.stops for x in e("SENT").values() if x.command == "news"}
    check(news == {"DoxsonSprint": 2, "Megabust": 2},
          "a route can be announced once its destinations become reachable in the same window")


def test_stop_announcements_follow_each_service_day():
    lua, req = runtime()
    load_all(lua, req, "{ BusNews = false, ArrivalHour = 21, WaitHours = 5, Trailwaze = false }")
    _load_timetable(lua, req)
    lua.execute("""
        ISUIElement = { derive = function() return {} end }
        HALOS = {}
        function HaloTextHelper.addGoodText(_, text) table.insert(HALOS, text) end
        STOP = MapToMapBus.stops.ky_louisville
        function getPlayer()
            return { getX = function() return STOP.x end, getY = function() return STOP.y end }
        end
    """)
    src = (LUA / "client" / "MapToMapBus" / "MapToMapBus_Client.lua").read_text(encoding="utf-8")
    lua.execute(src.replace('require "MapToMapBus/MapToMapBus_Timetable"', "").replace('require "ISUI/ISUIElement"', ""))
    e = lua.eval
    lua.execute("setClock(9, 0, 23); fire('EveryOneMinute'); fire('EveryOneMinute')")
    check(list(e("HALOS").values()) == ["IGUI_MapToMapBus_Here Slow Hound"],
          "the client announces a line only once at a stop in a boarding window")

    lua.execute("setClock(9, 1, 1); fire('EveryOneMinute')")
    check(e("#HALOS") == 1, "a boarding window crossing midnight still gets one announcement")

    lua.execute("setClock(9, 1, 21); fire('EveryOneMinute')")
    check(e("#HALOS") == 2, "the next service day gets a new announcement")

    lua.execute("SandboxVars.MapToMapBus.Trailwaze = true; fire('EveryOneMinute')")
    check(list(e("HALOS").values())[2:] == ["IGUI_MapToMapBus_Here Trailwaze"],
          "another line at the same stop gets its own announcement")
    lua.execute("STOP = MapToMapBus.stops.ky_muldraugh; fire('EveryOneMinute')")
    check(list(e("HALOS").values())[3:] == ["IGUI_MapToMapBus_Here Slow Hound"],
          "the same line at another stop gets its own announcement")


def test_expired_tickets_and_partial_refunds():
    lua, req = runtime()
    lua.execute("""
        function isServer() return true end
        NOW = 1000
        function getTimestampMs() return NOW end
        local store = {}
        ModData = {
            getOrCreate = function(key) store[key] = store[key] or {} return store[key] end,
            exists = function(key) return store[key] ~= nil end,
            get = function(key) return store[key] end,
        }
        P = makePlayer(10624, 9885, 100)
        function P:getUsername() return 'rider' end
        function P:getOnlineID() return 1 end
        function getOnlinePlayers() return List({P}) end
        function board()
            fire('OnClientCommand', 'MapToMapBus', 'ride', P,
                {from='ky_muldraugh', to='ky_louisville', line='SlowHound', playerNum=0})
        end
    """)
    load_all(lua, req, "{ TicketMinutes = 1, BusNews = false }")
    e = lua.eval
    lua.execute("board(); NOW = 61001; board()")
    check(e("P:money()") == 88, "a replacement purchase refunds the old expired fare before charging again")

    lua.execute("""
        INV = P:getInventory()
        ADD = INV.AddItem
        local available = 1
        function INV:AddItem(item)
            if available == 0 then return nil end
            available = available - 1
            return ADD(self, item)
        end
        NOW = 121002
        fire('EveryOneMinute')
    """)
    check(e("P:money()") == 89 and e("ModData.get('MapToMapBusRefunds').rider[1].count") == 11,
          "a partial refund keeps just the unpaid amount")
    lua.execute("INV.AddItem = ADD; fire('EveryOneMinute'); fire('EveryOneMinute')")
    check(e("P:money()") == 100 and e("ModData.get('MapToMapBusRefunds').rider") is None,
          "the unpaid amount is delivered once when inventory insertion works again")


def test_arrival_horn_and_single_player_calm():
    lua, req = runtime()
    load_all(lua, req, "{ BusNews = false, CalmMax = 0, ArrivalGraceSeconds = 0 }")
    _load_timetable(lua, req)
    lua.execute("""
        ISUIElement = { derive = function() return {} end }
        function getTimestampMs() return 1000 end
        COMMANDS = {}
        function sendClientCommand(_, _, command) table.insert(COMMANDS, command) end
        P = makePlayer(1, 1, 0)
        function P:getPlayerNum() return 0 end
        local function zombie()
            return {
                useless = false, targetsCleared = 0,
                getX = function() return 1 end, getY = function() return 1 end,
                isDead = function() return false end, hasModData = function() return false end,
                isUseless = function(self) return self.useless end,
                setUseless = function(self, value) self.useless = value end,
                setTarget = function(self) self.targetsCleared = self.targetsCleared + 1 end,
            }
        end
        Z1, Z2 = zombie(), zombie()
        function getCell() return { getZombieList = function() return List({Z1, Z2}) end } end
        function upvalue(fn, wanted)
            local i = 1
            while true do
                local name, value = debug.getupvalue(fn, i)
                assert(name, wanted)
                if name == wanted then return value, i end
                i = i + 1
            end
        end
    """)
    src = (LUA / "client" / "MapToMapBus" / "MapToMapBus_Client.lua").read_text(encoding="utf-8")
    lua.execute(src.replace('require "MapToMapBus/MapToMapBus_Timetable"', "").replace('require "ISUI/ISUIElement"', ""))
    lua.execute("""
        local handlers = Events.OnServerCommand.list
        local depart = upvalue(handlers[#handlers], 'depart')
        local finish = upvalue(depart, 'finish')
        START_GRACE = upvalue(finish, 'startGrace')
        CALM = upvalue(START_GRACE, 'calm')
        RELEASE = upvalue(upvalue(START_GRACE, 'stopTrip'), 'release')
        local _, slot = upvalue(CALM, 'trip')
        debug.setupvalue(CALM, slot, {calmed = {}, ticket = 1})
        CALM(P)
    """)
    e = lua.eval
    check(e("not Z1.useless and not Z2.useless and Z1.targetsCleared + Z2.targetsCleared == 0"),
          "zero CalmMax preserves zombie activity and targets")
    lua.execute("SandboxVars.MapToMapBus.CalmMax = 1; CALM(P); CALM(P)")
    check(e("Z1.useless and not Z2.useless and Z2.targetsCleared == 0"),
          "repeated calming respects the cap")
    lua.execute("RELEASE()")
    check(e("not Z1.useless"), "repeated calming preserves the zombie's original active state")

    lua.execute("function isClient() return true end; START_GRACE(P)")
    check(list(e("COMMANDS").values()) == ["landed", "protect", "done"],
          "zero multiplayer grace still announces arrival before closing the ticket")


def _all_lines_section(text):
    parts = str(text).split("IGUI_MapToMapBus_TT_AllLines")
    return parts[-1] if len(parts) > 1 else ""


def test_timetable_route_list_filters():
    """Every line's route lists only loaded or (in single player) enabled maps."""
    lua, req = runtime()
    load_all(lua, req)
    e = lua.eval
    _load_timetable(lua, req)
    lua.execute("setClock(9, 1, 10)")
    # A line whose only stop is on a map that is not loaded or enabled must be omitted.
    lua.execute("""
        MapToMapBus.addLine{ id = 'GhostLine', name = 'Ghost Line', kind = 'any' }
        MapToMapBus.addStop{ id = 'ghost_stop', name = 'Ghost Stop', map = 'GhostMap', x = 1, y = 1, lines = { 'GhostLine' } }
    """)
    section = _all_lines_section(e("MapToMapBus.timetableText(MapToMapBus.stops['ky_louisville'])"))
    check("Louisville, KY" in section and "Muldraugh, KY" in section,
          "loaded Kentucky stops stay on Every line's route")
    check("Park Central Square" not in section and "Battlefield, MO" not in section and "Springfield, MO" not in section,
          "Springfield stops are omitted when that map is not loaded or enabled")
    check("Testville Depot" not in section and "Testville North" not in section,
          "an unenabled map's stops are omitted from the route list")
    check("Ghost Line" not in section and "Ghost Stop" not in section,
          "a line with no reachable stops is omitted cleanly")

    # Single player, map enabled but not yet mounted: those stops are addable and listed.
    lua, req = runtime()
    lua.execute(f"GROUPS = {{ {KY_GROUP}, {{ 'Springfield, Missouri' }} }}")
    lua.execute("MapToMapBusJava = { check = function() return '' end }")
    load_all(lua, req)
    e = lua.eval
    _load_timetable(lua, req)
    lua.execute("setClock(9, 1, 10)")
    section = _all_lines_section(e("MapToMapBus.timetableText(MapToMapBus.stops['ky_louisville'])"))
    check("Park Central Square" in section and "Battlefield, MO" in section,
          "in single player, an enabled but not-yet-loaded map still appears on the route list")
    check("Testville Depot" not in section, "a map that is not enabled still does not appear")

    # Multiplayer cannot live-mount: enabled-but-unloaded stops drop off the list.
    lua.execute("function isServer() return true end")
    section = _all_lines_section(e("MapToMapBus.timetableText(MapToMapBus.stops['ky_louisville'])"))
    check("Park Central Square" not in section and "Battlefield, MO" not in section,
          "on a server, only loaded maps appear on the route list")
    check("Louisville, KY" in section and "Muldraugh, KY" in section,
          "loaded Kentucky stops remain listed on a server")


def test_line_mottos_follow_the_language():
    import json
    lua, req = runtime()
    load_all(lua, req)
    e = lua.eval
    en = json.loads((LUA / "shared" / "Translate" / "EN" / "IG_UI.json").read_text(encoding="utf-8"))
    for line_id in ("SlowHound", "DoxsonSprint", "Megabust", "Trailwaze"):
        key = f"IGUI_MapToMapBus_Motto_{line_id}"
        check(en.get(key) == e(f"MapToMapBus.lines['{line_id}'].motto"), f"{key} is the line's own motto in English")
    check(e("MapToMapBus.motto(MapToMapBus.lines['Megabust'])") == en["IGUI_MapToMapBus_Motto_Megabust"],
          "without a translation the line keeps its own motto")
    lua.execute("function getTextOrNull(k) if k == 'IGUI_MapToMapBus_Motto_Megabust' then return 'Billets dès dix dollars.' end end")
    check(e("MapToMapBus.motto(MapToMapBus.lines['Megabust'])") == "Billets dès dix dollars.", "a translated motto is used")
    check(e("MapToMapBus.pixelSafe('Billets dès dix dollars.')"), "accented Latin is pixel-safe")
    check(not e("MapToMapBus.pixelSafe('Пусть за рулём')") and not e("MapToMapBus.pixelSafe('运费十美元起')"),
          "Cyrillic and CJK are not pixel-safe (the ride screen keeps the English motto)")


if __name__ == "__main__":
    for name, fn in list(globals().items()):
        if name.startswith("test_"):
            fn()
    print("all passed")
