-- Map to Map Bus: self-test, for testing a build without playing it.
--
-- Off unless the file Zomboid/Lua/MapToMapBus_selftest.txt exists (on a
-- dedicated server: <cachedir>/Lua/). Then, once the world is up, the server
-- (or single player game) checks where every map, stop, spawn point and zone
-- ended up, and a client also checks its world map and that it agrees with the
-- server on where maps were moved. Each result is printed to the console as
--   [MapToMapBus] SELFTEST PASS|FAIL|SKIP|INFO ...
-- and written to Zomboid/Lua/MapToMapBus_selftest_<server|client|sp>.txt,
-- ending with a "DONE pass=N fail=M" line. Players never see any of it.

require "MapToMapBus/MapToMapBus_Core"

local M = MapToMapBus
local T = {}
M.selfTest = T

T.SWITCH = "MapToMapBus_selftest.txt"

function T.enabled()
	if not getFileReader then return false end
	local ok, r = pcall(getFileReader, T.SWITCH, false)
	if ok and r then
		pcall(function() r:close() end)
		return true
	end
	return false
end

function T.side()
	if isServer() then return "server" end
	if isClient() then return "client" end
	return "sp"
end

-- Results ---------------------------------------------------------------------

local lines, pass, fail = {}, 0, 0

function T.reset() lines, pass, fail = {}, 0, 0 end

function T.add(line)
	line = tostring(line)
	if line == "" then return end
	if line:sub(1, 4) == "PASS" then pass = pass + 1 elseif line:sub(1, 4) == "FAIL" then fail = fail + 1 end
	table.insert(lines, line)
	print("[MapToMapBus] SELFTEST " .. line)
end

function T.addAll(text)
	for line in tostring(text or ""):gmatch("[^\n]+") do T.add(line) end
end

function T.results() return lines, pass, fail end

function T.finish()
	T.add(string.format("DONE pass=%d fail=%d", pass, fail))
	if not getFileWriter then return end
	local ok, w = pcall(getFileWriter, "MapToMapBus_selftest_" .. T.side() .. ".txt", true, false)
	if ok and w then
		for _, l in ipairs(lines) do w:write(l .. "\r\n") end
		w:close()
	end
end

-- Checks ----------------------------------------------------------------------

local function inList(list, v)
	for _, x in ipairs(list) do if x == v then return true end end
	return false
end

local function ownerAt(x, y)
	local J = MapToMapBusJava
	if not (J and J.cellMap) then return nil end
	local ok, o = pcall(J.cellMap, x, y)
	if ok then return o end
	return nil
end

-- Every stop stands on its own world's ground, is served, and each loaded world has stops.
function T.checkStops()
	M.ensureAutoStops()
	local maps = M.loadedMaps()
	local onOwn, wrong, unknown, served = 0, {}, 0, 0
	local perWorld = {}
	for _, id in ipairs(M.stopOrder) do
		local s = M.stops[id]
		if M.groundDir(s.map, maps) then
			local x, y = s.x0 or s.x, s.y0 or s.y
			local o = ownerAt(x, y)
			if o == nil or o == "" then
				unknown = unknown + 1
				if #wrong < 5 then table.insert(wrong, id .. " at " .. x .. "," .. y .. " has no ground") end
			elseif inList(M.worldDirs(s.map), o) then
				onOwn = onOwn + 1
			elseif #wrong < 5 then
				table.insert(wrong, id .. " at " .. x .. "," .. y .. " stands on " .. o)
			end
			if M.stopLoaded(s, maps) then served = served + 1 end
			local w = M.worlds().byDir[s.map]
			if w then perWorld[w] = (perWorld[w] or 0) + 1 end
		end
	end
	local inWorld = 0
	for _, id in ipairs(M.stopOrder) do if M.groundDir(M.stops[id].map, maps) then inWorld = inWorld + 1 end end
	if inWorld == 0 then
		T.add("FAIL stops: no stops in this world")
	elseif onOwn == inWorld then
		T.add("PASS stops: all " .. inWorld .. " stops stand on their own map's ground")
	else
		T.add("FAIL stops: " .. (inWorld - onOwn) .. " of " .. inWorld .. " stops are off their map: " .. table.concat(wrong, "; "))
	end
	T.add((served == inWorld and "PASS" or "FAIL") .. " stops: " .. served .. " of " .. inWorld .. " stops are served")
	for _, w in ipairs(M.worlds().list) do
		local loaded = false
		for _, d in ipairs(w.dirs) do if maps[d] then loaded = true end end
		if loaded then
			local n = perWorld[w] or 0
			T.add((n > 0 and "PASS" or "FAIL") .. " stops: world \"" .. w.dirs[1] .. "\" has " .. n .. " stops")
		end
	end
	-- Every hub reaches every other world's hubs on the express.
	local hubs = {}
	for _, id in ipairs(M.stopOrder) do
		local s = M.stops[id]
		if s.hub and M.stopLoaded(s, maps) then table.insert(hubs, s) end
	end
	local express
	for _, lid in ipairs(M.lineOrder) do if M.lines[lid].kind == "express" then express = lid end end
	if express and #hubs > 1 then
		local short = {}
		for _, h in ipairs(hubs) do
			local n = 0
			for _ in pairs(M.destinations(h, express) or {}) do n = n + 1 end
			if n < #hubs - 1 and #short < 5 then table.insert(short, h.id .. " reaches " .. n) end
		end
		T.add((#short == 0 and "PASS" or "FAIL") .. " routes: the " .. express .. " links all " .. #hubs .. " hubs"
			.. (#short > 0 and (": " .. table.concat(short, "; ")) or ""))
	end
end

-- Every spawn point of every loaded folder lands on its own world's ground.
function T.checkSpawns()
	local maps = M.loadedMaps()
	local checked, bad, examples = 0, 0, {}
	-- Every folder of a world in this game: spawn-only folders (Real USA's towns) too.
	local dirs = {}
	for _, w in ipairs(M.worlds().list) do
		for _, d in ipairs(w.dirs) do
			if M.groundDir(d, maps) then table.insert(dirs, d) end
		end
	end
	for _, dir in ipairs(dirs) do
		for _, r in ipairs(M.regionsOf(dir)) do
			local pts = M.spawnPointsOf(r.file)
			local step = math.max(1, math.floor(#pts / 20))
			for i = 1, #pts, step do
				local p = pts[i]
				local o = ownerAt(p.x, p.y)
				checked = checked + 1
				if not (o and inList(M.worldDirs(dir), o)) then
					bad = bad + 1
					if #examples < 5 then table.insert(examples, r.name .. " " .. p.x .. "," .. p.y .. " on " .. tostring(o)) end
				end
			end
		end
	end
	if checked == 0 then
		T.add("SKIP spawns: no spawn points found")
	else
		T.add((bad == 0 and "PASS" or "FAIL") .. " spawns: " .. (checked - bad) .. " of " .. checked
			.. " sampled spawn points are on their own map's ground" .. (bad > 0 and (": " .. table.concat(examples, "; ")) or ""))
	end
end

function T.checkJava()
	local J = MapToMapBusJava
	if not (J and J.selfTestCells) then
		T.add("FAIL java: the Java side isn't loaded")
		return
	end
	T.addAll(J.selfTestCells())
	T.addAll(J.selfTestZones())
end

-- Runs ------------------------------------------------------------------------

local function guarded(name, fn)
	local ok, err = pcall(fn)
	if not ok then T.add("FAIL " .. name .. ": " .. tostring(err)) end
end

function T.runWorldChecks()
	guarded("java", T.checkJava)
	guarded("stops", T.checkStops)
	guarded("spawns", T.checkSpawns)
end

-- Server: the world checks, then compares each joining self-testing client's map placement.
local function serverRun()
	T.reset()
	T.add("INFO self-test on the " .. T.side() .. ", maps: " .. tostring(getWorld():getMap()):sub(1, 200))
	T.runWorldChecks()
	T.finish()
end

-- Client (or single player): the world checks, the world map, and agreement with the server.
local clientState
local function clientStep()
	local st = clientState
	if not st then return end
	st.ticks = st.ticks + 1
	if st.phase == "start" and st.ticks > 300 then
		T.reset()
		T.add("INFO self-test on the " .. T.side())
		T.runWorldChecks()
		if isClient() then
			local J = MapToMapBusJava
			sendClientCommand("MapToMapBusSelfTest", "shifts", { shifts = J and J.shifts and J.shifts() or "" })
		end
		st.phase, st.since = "worldmap", st.ticks
	elseif st.phase == "worldmap" and (st.ticks - st.since) % 120 == 0 then
		local J = MapToMapBusJava
		local text = J and J.selfTestWorldMap and J.selfTestWorldMap() or "FAIL worldmap: the Java side isn't loaded"
		local waiting = text:find("WAIT") ~= nil
		if not waiting or st.ticks - st.since > 3600 then
			T.addAll((text:gsub("WAIT", "FAIL")))
			-- The world map's frame: the player's own world, with the player in it.
			local p = getSpecificPlayer and getSpecificPlayer(0)
			if p and J and J.worldBox then
				local box = J.worldBox(p:getX(), p:getY())
				local a, b, c, d = tostring(box):match("^(-?%d+),(-?%d+),(-?%d+),(-?%d+)$")
				if box == "" then
					T.add("SKIP frame: one world loaded, the world map is the game's own")
				elseif a and p:getX() >= tonumber(a) and p:getX() <= tonumber(c) and p:getY() >= tonumber(b) and p:getY() <= tonumber(d) then
					T.add("PASS frame: the world map is framed to this player's world (" .. box .. "), player inside")
				else
					T.add("FAIL frame: the world map frame " .. tostring(box) .. " doesn't hold the player at "
						.. math.floor(p:getX()) .. "," .. math.floor(p:getY()))
				end
			end
			st.phase = isClient() and not st.agreed and "agree" or "done"
			st.since = st.ticks
		end
	elseif st.phase == "agree" and (st.agreed or st.ticks - st.since > 1800) then
		if not st.agreed then T.add("FAIL agree: the server didn't answer the self-test") end
		st.phase = "done"
	end
	if st.phase == "done" then
		clientState = nil
		Events.OnTick.Remove(clientStep)
		T.finish()
	end
end

function T.onServerAnswer(module, command, args)
	if module ~= "MapToMapBusSelfTest" or command ~= "agree" or not clientState then return end
	T.add(tostring(args and args.line or "FAIL agree: empty answer"))
	clientState.agreed = true
end

-- Any client can send this: a few answers a minute per player, and only so
-- much of what they sent is kept.
local answers = {}
function T.onClientCommand(module, command, player, args)
	if module ~= "MapToMapBusSelfTest" or command ~= "shifts" then return end
	local who = tostring(player and player:getUsername())
	local now = getTimestampMs and getTimestampMs() or 0
	local a = answers[who]
	if not a or now - a.since >= 60000 then
		a = { since = now, n = 0 }
		answers[who] = a
	end
	a.n = a.n + 1
	if a.n > 5 then return end
	local J = MapToMapBusJava
	local mine = J and J.shifts and J.shifts() or ""
	local theirs = tostring(type(args) == "table" and args.shifts or ""):sub(1, 2000)
	local line
	if mine == theirs then
		line = "PASS agree: client and server put the maps in the same places (" .. (mine == "" and "none moved" or mine:gsub("\t", " ")) .. ")"
	else
		line = "FAIL agree: the server moved maps " .. (mine == "" and "none" or mine:gsub("\t", " "))
			.. " but this client " .. (theirs == "" and "none" or theirs:gsub("\t", " "))
	end
	print("[MapToMapBus] SELFTEST " .. line .. " (" .. tostring(player and player:getUsername()) .. ")")
	sendServerCommand(player, "MapToMapBusSelfTest", "agree", { line = line })
end

if Events then
	if Events.OnServerStarted then
		Events.OnServerStarted.Add(function()
			if isServer() and T.enabled() then serverRun() end
		end)
	end
	if Events.OnClientCommand then Events.OnClientCommand.Add(T.onClientCommand) end
	if Events.OnServerCommand then Events.OnServerCommand.Add(T.onServerAnswer) end
	if Events.OnGameStart then
		Events.OnGameStart.Add(function()
			if isServer() or not T.enabled() then return end
			clientState = { ticks = 0, phase = "start" }
			Events.OnTick.Add(clientStep)
		end)
	end
end
