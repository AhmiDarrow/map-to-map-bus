-- Map to Map Bus: lines, stops and the timetable. Loaded on client and server.
--
-- A save loads one "world": the map folders the player picked on the new-game
-- screen (a map plus every map that lists it with lots=). A bus can only drive
-- to a stop whose map folder is in that world, so stops carry their map folder
-- and are hidden when getLotDirectories() does not list it.
--
-- Map makers add stops from their own mod (shared Lua, any load order):
--
--   require "MapToMapBus/MapToMapBus_Core"
--   MapToMapBus.addStop{
--     id = "springfield_square",        -- unique
--     name = "Springfield, MO - Park Central Square",
--     map = "Springfield, Missouri",    -- map folder under media/maps
--     x = 13340, y = 9143, z = 0,       -- curb tile; arrivals snap to open ground nearby
--     lines = { "SlowHound", "Megabust" },
--   }

MapToMapBus = MapToMapBus or {}
local M = MapToMapBus

M.MOD_ID = "MapToMapBus"
M.lines = M.lines or {}
M.lineOrder = M.lineOrder or {}
M.stops = M.stops or {}
M.stopOrder = M.stopOrder or {}

-- id: also the sandbox option name (MapToMapBus.<id> on/off, <id>Offset day shift).
-- offset: day shift used when the sandbox has no <id>Offset (lines added by other mods).
-- kind: where the line goes.
--   "express" runs hub to hub, between maps. Every hub is on it; no stop lists it.
--   "local"   runs within one map, between the stops that list it.
--   "link"    runs between maps, between the stops that list it (one or two a map).
--   "any"     (lines added by other mods, by default) between maps, any stop that lists it.
-- fare, farePerMile: the line's fare when the sandbox has no <id>Fare and
--   <id>FarePerMile: a base, plus this much per mile of the ride.
-- zombie: { outfit, female }: no longer used (each line's trophy is painted
--   into its bus's skin by tools/make_bus_model.py); kept for mods that set it.
function M.addLine(def)
	assert(def and def.id and def.name, "MapToMapBus.addLine needs id and name")
	def.motto = def.motto or ""
	def.kind = def.kind or "any"
	if not M.lines[def.id] then table.insert(M.lineOrder, def.id) end
	M.lines[def.id] = def
end

-- The line's motto in the player's language: IGUI_MapToMapBus_Motto_<id> when
-- the Translate files have it, else the motto the line was added with.
function M.motto(line)
	if not line then return "" end
	local key = "IGUI_MapToMapBus_Motto_" .. tostring(line.id)
	local text = getTextOrNull and getTextOrNull(key)
	if text and text ~= "" and text ~= key then return text end
	return line.motto or ""
end

-- True when the ride screen's pixel font (Basic Latin; accented letters lose
-- their accents) can draw text: no character past Latin Extended-B. Kahlua
-- strings are UTF-16 units, plain Lua's are UTF-8 bytes; both are covered.
function M.pixelSafe(text)
	text = tostring(text or "")
	for i = 1, #text do
		local b = string.byte(text, i)
		if b > 0x24F then return false end
		if b >= 0xCA and b <= 0xFF then
			local nxt = string.byte(text, i + 1)
			if nxt and nxt >= 0x80 and nxt <= 0xBF then return false end
		end
	end
	return true
end

function M.addStop(def)
	assert(def and def.id and def.map and def.x and def.y, "MapToMapBus.addStop needs id, map, x, y")
	def.z = def.z or 0
	def.name = def.name or def.id
	-- lines: the local and link lines that call here. hub = true: the map's hub,
	-- where the express calls and every local line of the map should call too.
	def.lines = def.lines or { "SlowHound" }
	-- booth = { x, y, f }: where the booth goes (its north-west square; f is
	-- "S" for a booth facing south, "E" for east). Kept as boothAt, since
	-- stop.booth is the booth actually standing.
	if def.booth then def.boothAt, def.booth = def.booth, nil end
	if not M.stops[def.id] then table.insert(M.stopOrder, def.id) end
	M.stops[def.id] = def
end

M.addLine{ id = "SlowHound", zombie = { outfit = "Retiree", female = 0 }, kind = "local", offset = 0, fare = 2, farePerMile = 0.40,    name = "Slow Hound",    color = { 0.55, 0.65, 0.85 }, motto = "Leave the driving to someone else." }
M.addLine{ id = "DoxsonSprint", zombie = { outfit = "FitnessInstructor", female = 100 }, kind = "express", offset = 0, fare = 20, farePerMile = 0.13, name = "Doxson Sprint", color = { 0.90, 0.55, 0.20 }, motto = "Nonstop, mostly." }
M.addLine{ id = "Megabust", zombie = { outfit = "Hobbo", female = 0 }, kind = "link", offset = 0, fare = 10, farePerMile = 0.06,     name = "Megabust",      color = { 0.95, 0.80, 0.15 }, motto = "Fares from ten dollars. Seats from none." }
M.addLine{ id = "Trailwaze", zombie = { outfit = "Ranger", female = 0 }, kind = "local", offset = 0, fare = 3, farePerMile = 0.40,    name = "Trailwaze",     color = { 0.35, 0.75, 0.45 }, motto = "The long way, every way." }

-- Sandbox ------------------------------------------------------------------

local function sv(key, fallback)
	local opts = SandboxVars and SandboxVars.MapToMapBus
	local v = opts and opts[key]
	if v == nil then return fallback end
	return v
end

function M.option(key, fallback) return sv(key, fallback) end

-- The timetable options, cleaned: interval >= 1 day, arrival hour, wait hours.
-- Use the fixed Arrival hour and Hours at the stop by default. Dawn to dusk
-- uses the game's seasonal daylight hours when enabled.
local function daylight()
	if sv("DawnToDusk", false) == false or not getClimateManager then return nil end
	local ok, dawn, dusk = pcall(function()
		local season = getClimateManager():getSeason()
		return season:getDawn(), season:getDusk()
	end)
	if not ok or not dawn or not dusk or dusk <= dawn then return nil end
	local arrive = math.floor(dawn)
	return arrive, math.max(1, math.ceil(dusk) - arrive)
end

function M.schedule()
	local interval = math.max(1, tonumber(sv("IntervalDays", 1)) or 1)
	local arrive, wait = daylight()
	if arrive then return interval, arrive, wait end
	return interval, tonumber(sv("ArrivalHour", 6)) or 6, tonumber(sv("WaitHours", 18)) or 18
end

-- First day a line calls: FirstDay plus the line's day shift.
local function firstDay(lineId)
	local line = M.lines[lineId]
	return (tonumber(sv("FirstDay", 0)) or 0) + (tonumber(sv(lineId .. "Offset", line and line.offset or 0)) or 0)
end
function M.enabled() return sv("Enabled", true) end

function M.lineEnabled(lineId)
	return M.lines[lineId] ~= nil and sv(lineId, true) ~= false
end

-- Fares go by distance: a base fare plus so much a km of the ride, so a hop
-- across town costs a few dollars and a ride to another map a good deal more.
-- A line's own <id>Fare and <id>FarePerMile options, else its addLine fare and
-- farePerMile, else FareCount and FarePerMile (lines added by other mods).
-- Fares and speeds are in US units (the game is set in Kentucky); distances
-- are worked out in km inside.
-- Returns the base and the price per km.
function M.fareRate(lineId)
	local line = lineId and M.lines[lineId]
	local base = lineId and sv(lineId .. "Fare", nil)
	if base == nil then base = line and line.fare or sv("FareCount", 10) end
	local perMile = lineId and sv(lineId .. "FarePerMile", nil)
	if perMile == nil then perMile = line and line.farePerMile or sv("FarePerMile", 0.08) end
	return math.max(0, tonumber(base) or 0), math.max(0, tonumber(perMile) or 0)
end

-- The fare for a ride from `from` to `to` on a line (without stops: the base
-- fare). Returns the item type and how many.
function M.fare(lineId, from, to)
	local base, perMile = M.fareRate(lineId)
	local km = from and to and M.rideKm(from, to) or 0
	return tostring(sv("FareItem", "Base.Money")), math.floor(base + perMile * km * M.MILES_PER_KM + 0.5)
end

-- Clock --------------------------------------------------------------------

-- Days since 1 March 0000 for a calendar date (month 1..12, day 1..31), so the
-- difference of two dates is a plain day count across months and leap years.
local function civilDays(y, m, d)
	if m <= 2 then y = y - 1; m = m + 12 end
	return 365 * y + math.floor(y / 4) - math.floor(y / 100) + math.floor(y / 400)
		+ math.floor((153 * (m - 3) + 2) / 5) + d
end
M.civilDays = civilDays

-- Whole calendar days since the game started (day 0 = the start date). Counted
-- from the game's own date, not its world age, which is anchored at 07:00 and
-- would count a game started before 07:00 a day early.
-- The world's start date (year, month, day; month and day 1-based). From the
-- sandbox settings, as the game itself sets it (SandboxOptions.applySettings:
-- 1993 + StartYear - 1): a multiplayer client's GameTime keeps its built-in
-- start date (2012), so on a server the timetable read from it was 19 years off.
local function startDate(gt)
	local y = SandboxVars and tonumber(SandboxVars.StartYear)
	local m = SandboxVars and tonumber(SandboxVars.StartMonth)
	local d = SandboxVars and tonumber(SandboxVars.StartDay)
	if y and m and d then return 1992 + y, m, d end
	return gt:getStartYear(), gt:getStartMonth() + 1, gt:getStartDay() + 1
end

function M.dayIndex()
	local gt = getGameTime()
	-- GameTime months and days are 0-based.
	local sy, sm, sd = startDate(gt)
	return civilDays(gt:getYear(), gt:getMonth() + 1, gt:getDay() + 1) - civilDays(sy, sm, sd)
end

function M.hour() return getGameTime():getTimeOfDay() end

-- Does this line call on this day?
-- Days between a line's calls. Lines between maps (the express, the links,
-- and lines other mods add without a kind) run every LinkIntervalDays (daily
-- by default), so there's always a way back to another map; lines within a
-- map every IntervalDays (also daily by default).
function M.interval(lineId)
	local line = M.lines[lineId]
	local kind = line and line.kind or "any"
	if kind ~= "local" then
		return math.max(1, tonumber(sv("LinkIntervalDays", 1)) or 1)
	end
	return (M.schedule())
end
function M.servesDay(lineId, day)
	if not M.lineEnabled(lineId) then return false end
	local interval = M.interval(lineId)
	local first = firstDay(lineId)
	if day < first then return false end
	return (day - first) % interval == 0
end

-- Is the bus at the stop right now?
function M.isBoarding(lineId)
	local day, hour = M.dayIndex(), M.hour()
	local _, arrive, wait = M.schedule()
	if M.servesDay(lineId, day) and hour >= arrive and hour < arrive + wait then return true end
	-- A window that runs past midnight belongs to the day before.
	if arrive + wait > 24 and M.servesDay(lineId, day - 1) and hour < arrive + wait - 24 then return true end
	return false
end

-- Next day (>= today) this line calls, or nil when it is off.
function M.nextServiceDay(lineId)
	if not M.lineEnabled(lineId) then return nil end
	local _, arrive, wait = M.schedule()
	local interval = M.interval(lineId)
	local today = M.dayIndex()
	local start = today
	if M.servesDay(lineId, today) and M.hour() >= arrive + wait then start = today + 1 end
	-- The first calling day on or after start, worked out directly.
	local first = firstDay(lineId)
	local d = math.max(start, first)
	return d + (interval - (d - first) % interval) % interval
end

-- World --------------------------------------------------------------------

function M.loadedMaps()
	local set = {}
	local dirs = getLotDirectories and getLotDirectories()
	if dirs then
		for i = 0, dirs:size() - 1 do set[dirs:get(i)] = true end
	end
	return set
end

-- The loaded folder whose ground a map folder stands on: itself when it has
-- its own ground, else the first of its map.info lots= that is loaded. Real
-- USA's towns are such folders ("RUSA Spawn 13 ...": spawn points only, on
-- "Real USA Country"'s ground). nil if none of it is in this world.
function M.groundDir(dir, maps)
	maps = maps or M.loadedMaps()
	if maps[dir] then return dir end
	local ok, info = pcall(getMapInfo, dir)
	local lots = ok and type(info) == "table" and info.lots
	if type(lots) == "table" then
		for _, l in ipairs(lots) do
			if maps[l] then return l end
		end
	elseif lots and lots.size then   -- a Java list
		for i = 0, lots:size() - 1 do
			if maps[lots:get(i)] then return lots:get(i) end
		end
	end
	return nil
end

-- Map folders can overlap (Real USA spans the whole country, Kentucky and
-- Springfield included). The game shows each cell as the first listed map that
-- has it, so a stop whose own map is in the save may still stand on another
-- map's ground. Such a stop is "shadowed": not served, and not offered.
-- Asked of the Java side once per stop (cells don't change hands mid-game);
-- without it, or when it can't tell, a listed map's stops are served as before.
local groundOwner = {}
function M.shadowedBy(stop)
	local known = groundOwner[stop.id]
	if known ~= nil then return known or nil end
	local J = MapToMapBusJava
	if not (J and J.cellMap) then return nil end
	local ok, owner = pcall(J.cellMap, stop.x0 or stop.x, stop.y0 or stop.y)
	if not ok or owner == nil or owner == "" then return nil end   -- can't tell (yet): ask again later
	-- Its own ground is any folder of its world: a town folder listed in the save
	-- itself (Real USA's "RUSA Spawn 13") still stands on the country folder's cells.
	local own = owner == stop.map or owner == M.groundDir(stop.map)
	if not own then
		for _, d in ipairs(M.worldDirs(stop.map)) do
			if d == owner then own = true; break end
		end
	end
	if own then
		groundOwner[stop.id] = false
		return nil
	end
	groundOwner[stop.id] = owner
	print("[MapToMapBus] stop " .. stop.id .. " (" .. stop.map .. ") isn't served: the game shows "
		.. owner .. " there (listed before " .. stop.map .. " in the map list)")
	return owner
end

function M.stopLoaded(stop, maps)
	return M.groundDir(stop.map, maps) ~= nil and not M.shadowedBy(stop)
end

-- Worlds ----------------------------------------------------------------------
-- Every installed, enabled map belongs to one world: the group of map folders
-- the new-game screen offers together (vanilla Kentucky is one, a standalone
-- map mod is usually another). A bus to a world that isn't in the save adds
-- that whole group to the save's map list (Java side, single player only).

-- Worlds are built from what the game itself says, never from map names:
--   * the new-game screen's map groups (MapGroups: the installed, enabled maps;
--     a dedicated server's lists only vanilla's here, so it is not enough);
--   * this save's own map list (the server's Map= line), and the loaded folders;
--   * each folder's map.info lots= (a folder that borrows another's ground, as
--     vanilla's town folders and Real USA's towns do, is in that folder's world).
-- Folders linked by any of these are one world.
local worldCache

local function lotsOf(dir)
	local ok, info = pcall(getMapInfo, dir)
	local lots = ok and type(info) == "table" and info.lots
	local out = {}
	if type(lots) == "table" then
		for _, l in ipairs(lots) do table.insert(out, l) end
	elseif lots and lots.size then
		for i = 0, lots:size() - 1 do table.insert(out, lots:get(i)) end
	end
	return out
end

local function saveMapList()
	local out = {}
	local ok, list = pcall(function() return getWorld():getMap() end)
	if ok and type(list) == "string" then
		for d in string.gmatch(list, "[^;]+") do
			d = d:match("^%s*(.-)%s*$")
			if d ~= "" then table.insert(out, d) end
		end
	end
	return out
end

function M.worlds()
	if worldCache then return worldCache end
	local order, parent = {}, {}
	local function add(d)
		if d and d ~= "" and not parent[d] then parent[d] = d; table.insert(order, d) end
	end
	local function root(d)
		while parent[d] ~= d do parent[d] = parent[parent[d]]; d = parent[d] end
		return d
	end
	local function link(a, b)
		add(a); add(b)
		local ra, rb = root(a), root(b)
		if ra ~= rb then parent[rb] = ra end
	end
	pcall(function()
		local groups = MapGroups.new()
		groups:createGroups()
		for i = 0, groups:getNumberOfGroups() - 1 do
			local dirs = groups:getMapDirectoriesInGroup(i)
			for j = 0, dirs:size() - 1 do
				add(dirs:get(j))
				if j > 0 then link(dirs:get(0), dirs:get(j)) end
			end
		end
	end)
	local saved = saveMapList()
	for _, d in ipairs(saved) do add(d) end
	for d in pairs(M.loadedMaps()) do add(d) end
	for i = 1, #order do   -- order grows as lots= brings in more folders
		for _, l in ipairs(lotsOf(order[i])) do link(l, order[i]) end
	end
	local list, byDir, byRoot = {}, {}, {}
	for _, d in ipairs(order) do
		local r = root(d)
		local w = byRoot[r]
		if not w then w = { dirs = {} }; byRoot[r] = w; table.insert(list, w) end
		table.insert(w.dirs, d)
		byDir[d] = w
	end
	-- Complete once the save's map list could be read (no game world at all:
	-- the tests, which give the folders directly).
	local complete = #saved > 0 or type(getWorld) ~= "function"
	local result = { list = list, byDir = byDir, complete = complete }
	if #list > 0 and complete then worldCache = result end   -- else asked again next time
	return result
end

function M.worldDirs(dir)
	local w = M.worlds().byDir[dir]
	return w and w.dirs or { dir }
end

-- True when the Java side can add maps to this save.
function M.canAddMaps()
	return MapToMapBusJava ~= nil and not isClient() and not isServer()
end

-- "loaded", "addable" or nil.
function M.reach(stop, maps)
	if M.stopLoaded(stop, maps) then return "loaded" end
	-- Its map is in the save, but another map's ground is there: out of reach.
	if M.groundDir(stop.map, maps) then return nil end
	if M.canAddMaps() and M.worlds().byDir[stop.map] then return "addable" end
	return nil
end

-- Automatic stops -------------------------------------------------------------
-- Maps that never heard of this mod still get stops, at the places the
-- new-game screen offers as spawn choices:
--   * a map folder with spawnregions.lua (most map mods): one stop per region,
--     named as the region is;
--   * a map folder with its own spawnpoints.lua (vanilla's town folders, such
--     as "West Point, KY"): one stop, named by the folder's map.info title.
-- Each stop sits at the region's most central spawn point. Spawn points are
-- usually inside houses, so riders are put on the nearest open ground.
-- A folder with no spawn data gets one stop at its map.info centre (zoomX/Y).
-- A world with stops of its own (registered with addStop) gets none of these.

-- Old-style spawn points (worldX/worldY plus posX/posY) count in 300-tile cells.
local OLD_CELL = 300

-- All points of a spawn file, as { x, y } in world tiles.
local function spawnPointsOf(file)
	local saved = SpawnPoints
	SpawnPoints = nil
	local ok = pcall(reloadLuaFile, file)
	local fn = SpawnPoints
	SpawnPoints = saved
	if not ok or type(fn) ~= "function" then return {} end
	local ok2, byProfession = pcall(fn)
	if not ok2 or type(byProfession) ~= "table" then return {} end
	local out = {}
	for _, list in pairs(byProfession) do
		if type(list) == "table" then
			for _, p in ipairs(list) do
				local x, y = tonumber(p.posX), tonumber(p.posY)
				if x and y then
					if p.worldX and p.worldY then
						x = tonumber(p.worldX) * OLD_CELL + x
						y = tonumber(p.worldY) * OLD_CELL + y
					end
					table.insert(out, { x = math.floor(x), y = math.floor(y) })
				end
			end
		end
	end
	return out
end
M.spawnPointsOf = spawnPointsOf

-- The point nearest the median of all points: central, and always a real spawn point.
local function centralPoint(points)
	if #points == 0 then return nil end
	local xs, ys = {}, {}
	for i, p in ipairs(points) do xs[i], ys[i] = p.x, p.y end
	table.sort(xs); table.sort(ys)
	local mx, my = xs[math.floor((#xs + 1) / 2)], ys[math.floor((#ys + 1) / 2)]
	local best, bestD
	for _, p in ipairs(points) do
		local d = (p.x - mx) ^ 2 + (p.y - my) ^ 2
		if not bestD or d < bestD then best, bestD = p, d end
	end
	return best
end
M.centralPoint = centralPoint

-- The spawn regions of one map folder: { { name, file } }.
local function regionsOf(dir)
	local base = "media/maps/" .. dir .. "/"
	if fileExists(base .. "spawnregions.lua") then
		local saved = SpawnRegions
		SpawnRegions = nil
		local ok = pcall(reloadLuaFile, base .. "spawnregions.lua")
		local fn = SpawnRegions
		SpawnRegions = saved
		if ok and type(fn) == "function" then
			local ok2, list = pcall(fn)
			if ok2 and type(list) == "table" then
				local out = {}
				for _, r in ipairs(list) do
					if r.name and r.file then table.insert(out, { name = r.name, file = r.file }) end
				end
				if #out > 0 then return out end
			end
		end
	end
	if fileExists(base .. "spawnpoints.lua") then
		local ok, info = pcall(getMapInfo, dir)
		return { { name = ok and info and info.title or dir, file = base .. "spawnpoints.lua" } }
	end
	return {}
end
M.regionsOf = regionsOf

-- A map's automatic stops get routes the way registered ones do: the town
-- with the most spawn points is the hub (the express calls there, both local
-- lines too); the other towns take the two local lines in turn; the biggest of
-- them is the cheap link to other maps (the hub, if it is the only town).
local function addAutoStops(dir)
	local towns = {}
	for _, r in ipairs(regionsOf(dir)) do
		local pts = spawnPointsOf(r.file)
		local p = centralPoint(pts)
		if p then table.insert(towns, { r = r, p = p, n = #pts }) end
	end
	if #towns == 0 then
		local ok, info = pcall(getMapInfo, dir)
		local x, y = ok and info and tonumber(info.zoomX), ok and info and tonumber(info.zoomY)
		if x and y and (x ~= 0 or y ~= 0) then
			M.addStop{ id = "auto:" .. dir, name = (info.title or dir), map = dir, x = math.floor(x), y = math.floor(y),
				lines = { "SlowHound", "Trailwaze", "Megabust" }, hub = true, auto = true }
			return 1
		end
		return 0
	end
	local hub, link = 1, nil
	for i, t in ipairs(towns) do if t.n > towns[hub].n then hub = i end end
	for i, t in ipairs(towns) do
		if i ~= hub and (not link or t.n > towns[link].n) then link = i end
	end
	link = link or hub
	local turn = 0
	for i, t in ipairs(towns) do
		local lines
		if i == hub then
			lines = { "SlowHound", "Trailwaze" }
		else
			turn = turn + 1
			lines = { turn % 2 == 1 and "SlowHound" or "Trailwaze" }
		end
		if i == link then table.insert(lines, "Megabust") end
		M.addStop{ id = "auto:" .. dir .. ":" .. t.r.name, name = t.r.name, map = dir, x = t.p.x, y = t.p.y,
			lines = lines, hub = i == hub or nil, auto = true }
	end
	return #towns
end

local autoDone = false
function M.ensureAutoStops()
	-- Registered stops follow their map if it was moved off another (MapToMapBus_Relocate).
	if M.placeStops then M.placeStops() end
	if autoDone or sv("AutoStops", true) == false then return end
	local all = M.worlds()
	local worlds = all.list
	-- Only from the whole picture: stops are made once, so not from a partial one.
	if not all.complete or #worlds == 0 or (#worlds == 1 and #worlds[1].dirs == 0) then return end
	autoDone = true
	local covered = {}
	for _, id in ipairs(M.stopOrder) do covered[M.stops[id].map] = true end
	for _, w in ipairs(worlds) do
		local has = false
		for _, d in ipairs(w.dirs) do if covered[d] then has = true end end
		if not has then
			local n = 0
			for _, dir in ipairs(w.dirs) do n = n + addAutoStops(dir) end
			if n > 0 then
				print("[MapToMapBus] automatic stops: " .. n .. " for " .. table.concat(w.dirs, ", "):sub(1, 120)
					.. (#w.dirs > 3 and " ..." or ""))
			end
		end
	end
end

local function hasLine(stop, lineId)
	local line = M.lines[lineId]
	if line and line.kind == "express" then return stop.hub == true end
	for _, l in ipairs(stop.lines) do if l == lineId then return true end end
	return false
end
M.hasLine = hasLine

-- Every line that calls at a stop, in line order (a hub gets the express too).
function M.linesAt(stop)
	local out = {}
	for _, id in ipairs(M.lineOrder) do
		if hasLine(stop, id) then table.insert(out, id) end
	end
	return out
end

-- Does `lineId` run from `from` to `to`? (Ignores the timetable and the world.)
local function routes(from, to, lineId)
	local line = M.lines[lineId]
	if not line or from == to or not hasLine(from, lineId) or not hasLine(to, lineId) then return false end
	if line.kind == "local" then
		return from.map == to.map and sv("LocalLines", true) ~= false
	end
	return from.map ~= to.map
end
M.routes = routes

-- Stops on this line you can ride to from `from`, in this world or another.
function M.destinations(from, lineId)
	M.ensureAutoStops()
	local out, maps = {}, M.loadedMaps()
	for _, id in ipairs(M.stopOrder) do
		local s = M.stops[id]
		if routes(from, s, lineId) and M.reach(s, maps) then
			table.insert(out, s)
		end
	end
	return out
end

-- Loaded stop within StopRadius of x,y, nearest first.
function M.stopNear(x, y)
	M.ensureAutoStops()
	local r = tonumber(sv("StopRadius", 12)) or 12
	local best, bestD, maps = nil, nil, M.loadedMaps()
	for _, id in ipairs(M.stopOrder) do
		local s = M.stops[id]
		local dx, dy = s.x - x, s.y - y
		local d = dx * dx + dy * dy
		if d <= r * r and M.stopLoaded(s, maps) and (not bestD or d < bestD) then
			best, bestD = s, d
		end
	end
	return best
end

-- Can `from` -> `to` on `lineId` leave now? Returns ok, reasonKey.
function M.canRide(from, to, lineId)
	if not M.enabled() then return false, "IGUI_MapToMapBus_Off" end
	if not from or not to or not M.lines[lineId] then return false, "IGUI_MapToMapBus_NoRoute" end
	if not routes(from, to, lineId) then return false, "IGUI_MapToMapBus_NoRoute" end
	if not M.lineEnabled(lineId) then return false, "IGUI_MapToMapBus_Off" end
	if not M.stopLoaded(from) then return false, "IGUI_MapToMapBus_NoRoute" end
	if not M.reach(to) then return false, "IGUI_MapToMapBus_NotInWorld" end
	if not M.isBoarding(lineId) then return false, "IGUI_MapToMapBus_NotHere" end
	return true
end

-- Trip length ----------------------------------------------------------------
-- Stops may say where they are in the real world (lat, lon in degrees). Then a
-- ride takes the great-circle distance at the bus speed, plus half an hour of
-- stops. Within one map without coordinates, a tile is a metre. Otherwise the
-- sandbox ride length is used. The clock moves forward by this on arrival.

local EARTH_KM = 6371
M.MILES_PER_KM = 0.621371

-- The bus's speed in km/h, from the sandbox Bus speed (mph).
function M.busKmh()
	return math.max(6, tonumber(sv("BusSpeedMph", 45)) or 45) / M.MILES_PER_KM
end

function M.distanceKm(a, b)
	if a.lat and a.lon and b.lat and b.lon then
		local r = math.pi / 180
		local dlat, dlon = (b.lat - a.lat) * r, (b.lon - a.lon) * r
		local h = math.sin(dlat / 2) ^ 2 + math.cos(a.lat * r) * math.cos(b.lat * r) * math.sin(dlon / 2) ^ 2
		return 2 * EARTH_KM * math.asin(math.min(1, math.sqrt(h)))
	end
	if a.map == b.map then
		local dx, dy = a.x - b.x, a.y - b.y
		return math.sqrt(dx * dx + dy * dy) / 1000
	end
	return nil
end

-- How far a ride goes, for its fare: the real distance, or (stops that
-- don't say where they are) the sandbox ride length at the bus speed.
function M.rideKm(from, to)
	local km = M.distanceKm(from, to)
	if km then return km end
	return math.max(0, tonumber(sv("TravelHours", 6)) or 6) * M.busKmh()
end

function M.tripHours(from, to)
	local km = from and to and M.distanceKm(from, to)
	if not km then return math.max(0, tonumber(sv("TravelHours", 6)) or 6) end
	return km / M.busKmh() + math.max(0, tonumber(sv("StopHours", 0.5)) or 0.5)
end

-- The parked bus's horn at a square: "beep beep", two short taps. The game's
-- van horn sound loops like a held horn (played as a one-off world sound it
-- never stops), so each tap is played on a world emitter and stopped.
M.HONK = { { 0, 220 }, { 380, 600 } }   -- each tap: start, stop (ms)
local steps = {}

local function nowMs()
	local ok, ms = pcall(getTimestampMs)
	return ok and ms or 0
end

local function honkTick()
	local now = nowMs()
	local i = 1
	while i <= #steps do   -- in order: a tap's start runs before its stop even in a slow frame
		local s = steps[i]
		if now >= s.at then
			table.remove(steps, i)
			pcall(s.run)
		else
			i = i + 1
		end
	end
	if #steps == 0 then Events.OnTick.Remove(honkTick) end
end

function M.honk(x, y, z)
	local ok, emitter = pcall(function() return getWorld():getFreeEmitter(x + 0.5, y + 0.5, z or 0) end)
	if not ok or not emitter then return end
	local start = nowMs()
	if #steps == 0 then Events.OnTick.Add(honkTick) end
	for _, tap in ipairs(M.HONK) do
		local id
		table.insert(steps, { at = start + tap[1], run = function() id = emitter:playSound("VehicleHornVan") end })
		table.insert(steps, { at = start + tap[2], run = function() if id then emitter:stopSound(id) end end })
	end
end

-- What the rider has toward the fare: the fare item, and for money, each
-- bundle as the hundred bills it holds. Returns enough, have.
M.BUNDLE, M.BUNDLE_COUNT = "Base.MoneyBundle", 100
function M.fareFunds(player, item)
	local inv = player:getInventory()
	local have = inv:getCountTypeRecurse(item)
	if item == "Base.Money" then have = have + M.BUNDLE_COUNT * inv:getCountTypeRecurse(M.BUNDLE) end
	return have
end

function M.countFare(player, lineId, from, to)
	local item, count = M.fare(lineId, from, to)
	if count <= 0 then return true, 0 end
	local have = M.fareFunds(player, item)
	return have >= count, have
end
