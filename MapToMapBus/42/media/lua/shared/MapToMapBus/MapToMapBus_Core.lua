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
function M.addLine(def)
	assert(def and def.id and def.name, "MapToMapBus.addLine needs id and name")
	if not M.lines[def.id] then table.insert(M.lineOrder, def.id) end
	M.lines[def.id] = def
end

function M.addStop(def)
	assert(def and def.id and def.map and def.x and def.y, "MapToMapBus.addStop needs id, map, x, y")
	def.z = def.z or 0
	def.name = def.name or def.id
	def.lines = def.lines or { "SlowHound" }
	if not M.stops[def.id] then table.insert(M.stopOrder, def.id) end
	M.stops[def.id] = def
end

M.addLine{ id = "SlowHound", offset = 0,    name = "Slow Hound",    color = { 0.55, 0.65, 0.85 }, motto = "Leave the driving to someone else." }
M.addLine{ id = "DoxsonSprint", offset = 2, name = "Doxson Sprint", color = { 0.90, 0.55, 0.20 }, motto = "Nonstop, mostly." }
M.addLine{ id = "Megabust", offset = 4,     name = "Megabust",      color = { 0.95, 0.80, 0.15 }, motto = "Fares from one dollar. Seats from none." }
M.addLine{ id = "Trailwaze", offset = 6,    name = "Trailwaze",     color = { 0.35, 0.75, 0.45 }, motto = "The long way, every way." }

-- Sandbox ------------------------------------------------------------------

local function sv(key, fallback)
	local opts = SandboxVars and SandboxVars.MapToMapBus
	local v = opts and opts[key]
	if v == nil then return fallback end
	return v
end

function M.option(key, fallback) return sv(key, fallback) end
function M.enabled() return sv("Enabled", true) end

function M.lineEnabled(lineId)
	return M.lines[lineId] ~= nil and sv(lineId, true) ~= false
end

function M.fare()
	return tostring(sv("FareItem", "Base.Money")), tonumber(sv("FareCount", 10)) or 0
end

-- Clock --------------------------------------------------------------------

-- Whole days since the game started, counted at midnight (day 0 = start day).
function M.dayIndex()
	local gt = getGameTime()
	local lastMidnight = gt:getWorldAgeHours() - gt:getTimeOfDay()
	return math.ceil(lastMidnight / 24 - 0.0001)
end

function M.hour() return getGameTime():getTimeOfDay() end

-- Does this line call on this day?
function M.servesDay(lineId, day)
	if not M.lineEnabled(lineId) then return false end
	local interval = math.max(1, tonumber(sv("IntervalDays", 7)) or 7)
	local first = (tonumber(sv("FirstDay", 1)) or 1) + (tonumber(sv(lineId .. "Offset", M.lines[lineId].offset or 0)) or 0)
	if day < first then return false end
	return (day - first) % interval == 0
end

-- Is the bus at the stop right now?
function M.isBoarding(lineId)
	local day, hour = M.dayIndex(), M.hour()
	local arrive = tonumber(sv("ArrivalHour", 9)) or 9
	local wait = tonumber(sv("WaitHours", 3)) or 3
	if M.servesDay(lineId, day) and hour >= arrive and hour < arrive + wait then return true end
	-- A window that runs past midnight belongs to the day before.
	if arrive + wait > 24 and M.servesDay(lineId, day - 1) and hour < arrive + wait - 24 then return true end
	return false
end

-- Next day (>= today) this line calls, or nil when it is off.
function M.nextServiceDay(lineId)
	if not M.lineEnabled(lineId) then return nil end
	local today = M.dayIndex()
	local arrive = tonumber(sv("ArrivalHour", 9)) or 9
	local wait = tonumber(sv("WaitHours", 3)) or 3
	local start = today
	if M.servesDay(lineId, today) and M.hour() >= arrive + wait then start = today + 1 end
	local interval = math.max(1, tonumber(sv("IntervalDays", 7)) or 7)
	for d = start, start + interval + 400 do
		if M.servesDay(lineId, d) then return d end
	end
	return nil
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

function M.stopLoaded(stop, maps)
	maps = maps or M.loadedMaps()
	return maps[stop.map] == true
end

-- Maps that never heard of this mod still get one stop: the point their
-- map.info centers the spawn map on (zoomX/zoomY), served by every line.
-- A map that registers its own stops gets no automatic one.
local autoDone = false
function M.ensureAutoStops()
	if autoDone or sv("AutoStops", true) == false then return end
	local dirs = getLotDirectories and getLotDirectories()
	if not dirs or dirs:size() == 0 then return end
	autoDone = true
	local covered = {}
	for _, id in ipairs(M.stopOrder) do covered[M.stops[id].map] = true end
	for i = 0, dirs:size() - 1 do
		local dir = dirs:get(i)
		if not covered[dir] then
			local ok, info = pcall(getMapInfo, dir)
			local x, y = ok and info and tonumber(info.zoomX), ok and info and tonumber(info.zoomY)
			if x and y and (x ~= 0 or y ~= 0) then
				M.addStop{ id = "auto:" .. dir, name = (info.title or dir), map = dir,
					x = math.floor(x), y = math.floor(y), lines = M.lineOrder, auto = true }
			end
		end
	end
end

local function hasLine(stop, lineId)
	for _, l in ipairs(stop.lines) do if l == lineId then return true end end
	return false
end
M.hasLine = hasLine

-- Stops on this line you can ride to from `from`.
function M.destinations(from, lineId)
	M.ensureAutoStops()
	local out, maps = {}, M.loadedMaps()
	local sameMap = sv("SameMapTrips", false)
	for _, id in ipairs(M.stopOrder) do
		local s = M.stops[id]
		if s ~= from and hasLine(s, lineId) and M.stopLoaded(s, maps)
			and (sameMap or s.map ~= from.map) then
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
	if not hasLine(from, lineId) or not hasLine(to, lineId) then return false, "IGUI_MapToMapBus_NoRoute" end
	if not M.stopLoaded(to) then return false, "IGUI_MapToMapBus_NotInWorld" end
	if to.map == from.map and not sv("SameMapTrips", false) then return false, "IGUI_MapToMapBus_NoRoute" end
	if not M.isBoarding(lineId) then return false, "IGUI_MapToMapBus_NotHere" end
	return true
end

function M.countFare(player)
	local item, count = M.fare()
	if count <= 0 then return true, 0 end
	local have = player:getInventory():getCountTypeRecurse(item)
	return have >= count, have
end
