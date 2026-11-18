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
    for start in (7, 9, 20, 0, 5):
        lua.execute(f"setClock({start}, 0, {start})")
        check(e("MapToMapBus.dayIndex()") == 0, f"start {start}:00 is day 0")
        lua.execute(f"setClock({start}, 0, 23)")
        check(e("MapToMapBus.dayIndex()") == 0, f"start {start}:00, 23:00 the same day is still day 0")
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
    names = sorted(str(s.name) for s in e("MapToMapBus.destinations(mul, 'SlowHound')").values())
    check(names == ["Louisville, KY", "March Ridge, KY", "Rosewood, KY", "Valley Station, KY", "West Point, KY"],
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
    lua.execute("setClock(9, 5, 10)")   # Megabust: first day 1, shifted four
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
    cmd, why, _ = ride(51740, 47543, 15)
    check(cmd == "denied" and why == "IGUI_MapToMapBus_NotHere", "no bus on day 2")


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
        MOVES, SAFE = {}, {}
        MapToMapBusJava = {
            serverTeleport = function(p, x, y, z) table.insert(MOVES, { x = x, y = y }) return true end,
            serverProtect = function(p, on) table.insert(SAFE, on) return true end }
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
    lua.execute("mul = MapToMapBus.stops.ky_muldraugh")
    lua.execute("fire('OnClientCommand', 'MapToMapBus', 'move', P, { x = 1000, y = 1000, z = 0 })")
    check(e("#MOVES") == 0, "a move anywhere but the ticket's stop is refused")
    lua.execute("fire('OnClientCommand', 'MapToMapBus', 'move', P, { x = mul.x + 3, y = mul.y - 2, z = 0 })")
    check(e("#MOVES") == 1 and e("MOVES[1].x") == e("mul.x + 3"), "a move to the ticket's stop: the server teleports them")
    lua.execute("fire('OnClientCommand', 'MapToMapBus', 'protect', P, { on = false })")
    check(e("SAFE[2]") is False and e("P.md.MapToMapBusSafe") is None, "the end of the grace: back to normal")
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
    load_all(lua, req)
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


if __name__ == "__main__":
    for name, fn in list(globals().items()):
        if name.startswith("test_"):
            fn()
    print("all passed")
