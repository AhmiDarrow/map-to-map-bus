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
local ALL = { "SlowHound", "DoxsonSprint", "Megabust", "Trailwaze" }
MapToMapBus.addStop{ id = "tv_depot", name = "Testville Depot", map = "Testville", x = 51740, y = 47543, lines = ALL }
MapToMapBus.addStop{ id = "tv_north", name = "Testville North", map = "Testville", x = 51740, y = 40000, lines = { "DoxsonSprint" } }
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
    rawset(t, k, e)
    return e
end })
function fire(name, ...) for _, f in ipairs(Events[name].list) do f(...) end end

CLOCK = { age = 0, tod = 9 }
function getGameTime()
    return { getWorldAgeHours = function() return CLOCK.age end,
             getTimeOfDay = function() return CLOCK.tod end }
end
-- Set the clock to `day` days after a game that started at `startHour`.
function setClock(startHour, day, hour)
    CLOCK.age = day * 24 + hour - startHour
    CLOCK.tod = hour
end

LOTS = List({ "Muldraugh, KY" })
function getLotDirectories() return LOTS end
MAPINFO = {}
function getMapInfo(dir) return MAPINFO[dir] end
ACTIVE = List({ "MapToMapBus" })
function getActivatedMods() return ACTIVE end
function isServer() return false end

SENT = {}
function sendServerCommand(player, module, command, args)
    table.insert(SENT, { module = module, command = command, args = args })
end
function sendRemoveItemFromContainer() end

function makePlayer(x, y, money)
    local items = {}
    for i = 1, money do items[i] = { type = "Base.Money" } end
    local inv = {}
    function inv:getCountTypeRecurse(t) local n = 0 for _, it in ipairs(items) do if it.type == t then n = n + 1 end end return n end
    function inv:getFirstTypeRecurse(t)
        for _, it in ipairs(items) do if it.type == t then
            it.getContainer = function() return { DoRemoveItem = function(_, item)
                for i, x in ipairs(items) do if x == item then table.remove(items, i) return end end end } end
            return it end end
    end
    return { getX = function() return x end, getY = function() return y end,
             getVehicle = function() return nil end,
             getInventory = function() return inv end, money = function() return #items end }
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
    req("MapToMapBus/MapToMapBus_Core")
    req("MapToMapBus/Stops/Vanilla_Kentucky")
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
    for start in (7, 9, 20, 0):
        lua.execute(f"setClock({start}, 0, {start})")
        check(e("MapToMapBus.dayIndex()") == 0, f"start {start}:00 is day 0")
        lua.execute(f"setClock({start}, 3, 1)")
        check(e("MapToMapBus.dayIndex()") == 3, f"start {start}:00, 01:00 three days on is day 3")
    # Defaults: weekly, first day 1, Slow Hound offset 0, Doxson Sprint offset 2.
    check(e("MapToMapBus.servesDay('SlowHound', 1)") and e("MapToMapBus.servesDay('SlowHound', 8)"),
          "Slow Hound calls on days 1 and 8")
    check(not e("MapToMapBus.servesDay('SlowHound', 0)") and not e("MapToMapBus.servesDay('SlowHound', 2)"),
          "Slow Hound skips days 0 and 2")
    check(e("MapToMapBus.servesDay('DoxsonSprint', 3)"), "Doxson Sprint shifted two days")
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
    # Kentucky-only world: Springfield stops are not there at all.
    check(e("MapToMapBus.stopNear(51740, 47543)") is None, "Testville stop hidden in a Kentucky world")
    check(len(list(e("MapToMapBus.destinations(mul, 'SlowHound')").values())) == 0,
          "KY stop has nowhere to go with same-map trips off")
    lua.execute("LOTS = List({ 'Testville', 'Muldraugh, KY' })")
    names = sorted(str(s.name) for s in e("MapToMapBus.destinations(sq, 'SlowHound')").values())
    check(names == ["Brandenburg, KY", "Echo Creek, KY", "Muldraugh, KY", "Riverside, KY", "West Point, KY"],
          "combined world: Slow Hound from Testville reaches the five KY Slow Hound towns")
    check(e("MapToMapBus.stopNear(51745, 47540).id") == "tv_depot", "standing at the depot finds its stop")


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

    def ride(x, y, money, frm="tv_depot", to="ky_muldraugh", line="SlowHound"):
        lua.execute(f"SENT = {{}}; P = makePlayer({x}, {y}, {money})")
        lua.execute(f"fire('OnClientCommand', 'MapToMapBus', 'ride', P, {{ from = '{frm}', to = '{to}', line = '{line}' }})")
        last = e("SENT[#SENT]")
        return str(last.command), (str(last.args.reason) if last.args.reason else None), e("P.money()")

    lua.execute("setClock(9, 1, 10)")
    cmd, _, left = ride(51740, 47543, 15)
    check(cmd == "depart" and left == 5, "on time with 15 money: departs, fare of 10 taken")
    cmd, why, left = ride(51740, 47543, 4)
    check(cmd == "denied" and why == "IGUI_MapToMapBus_NoFare" and left == 4, "short of the fare: denied, nothing taken")
    cmd, why, _ = ride(51000, 47000, 15)
    check(cmd == "denied" and why == "IGUI_MapToMapBus_TooFar", "away from the stop: denied")
    cmd, why, _ = ride(51740, 47543, 15, to="ky_rosewood")
    check(cmd == "denied" and why == "IGUI_MapToMapBus_NoRoute", "Slow Hound doesn't serve Rosewood")
    cmd, why, _ = ride(51740, 47543, 15, to="tv_north", line="DoxsonSprint")
    check(cmd == "denied", "same-map ride refused while SameMapTrips is off")
    lua.execute("setClock(9, 2, 10)")
    cmd, why, _ = ride(51740, 47543, 15)
    check(cmd == "denied" and why == "IGUI_MapToMapBus_NotHere", "no bus on day 2")


if __name__ == "__main__":
    for name, fn in list(globals().items()):
        if name.startswith("test_"):
            fn()
    print("all passed")
