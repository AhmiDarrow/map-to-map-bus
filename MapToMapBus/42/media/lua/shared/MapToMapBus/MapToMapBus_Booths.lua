-- Map to Map Bus: where each stop's booth stands, shared by both sides.
-- The booths and parked buses are tiles from MapToMapBus.pack, drawn by
-- tools/make_tiles.py; MapToMapBus_Tiles.lua says which sprite goes where.
-- Placement itself is server Lua (server/MapToMapBus/MapToMapBus_Sites.lua).
require "MapToMapBus/MapToMapBus_Core"
require "MapToMapBus/MapToMapBus_Tiles"

local M = MapToMapBus

-- The save's record: booths[stopId] = { x, y, z, f } (the booth's north-west
-- square and its facing), buses[stopId] = { line, x, y, z, f }.
function M.siteData()
	local d = ModData.getOrCreate("MapToMapBus")
	d.booths = d.booths or {}
	d.buses = d.buses or {}
	return d
end

-- A booth facing south has its kerb (where riders wait) on its front row;
-- one facing east has it on its east column. The bus parks beyond the kerb.
-- Offsets from the booth's north-west square.
M.LAYOUT = {
	S = { kerb = { 1, 1 }, bus = { -1, 2 }, busFacing = "E", site = { -1, 0, 3, 3 } },
	E = { kerb = { 1, 1 }, bus = { 2, -1 }, busFacing = "N", site = { 0, -1, 3, 3 } },
}

-- Move a stop to its booth's kerb. The registered spot is kept in x0/y0, so a
-- new search starts from where the map maker put the stop, not from the booth.
function M.applyBooth(stop, b)
	if not stop then return end
	M.stopGen = (M.stopGen or 0) + 1   -- stops moved: indexes by position are rebuilt
	stop.x0, stop.y0 = stop.x0 or stop.x, stop.y0 or stop.y
	if b then
		local k = M.LAYOUT[b.f].kerb
		stop.x, stop.y, stop.z, stop.booth = b.x + k[1], b.y + k[2], b.z, b
	else
		stop.x, stop.y, stop.booth = stop.x0, stop.y0, nil
	end
end

-- A booth record as the server writes it: whole finite numbers and a known facing.
local function validBooth(b)
	if type(b) ~= "table" or not M.LAYOUT[b.f] then return false end
	for _, k in ipairs({ "x", "y", "z" }) do
		local v = b[k]
		if type(v) ~= "number" or v ~= v or v < -1e7 or v > 1e7 or v ~= math.floor(v) then return false end
	end
	return true
end
M.validBooth = validBooth

function M.applyBooths()
	if not ModData.exists("MapToMapBus") then return end
	local booths = M.siteData().booths
	if type(booths) ~= "table" then return end
	for id, stop in pairs(M.stops) do
		local b = booths[id]
		if b and not validBooth(b) then
			print("[MapToMapBus] ignoring a malformed booth record for " .. tostring(id))
			b = nil
		end
		if b and (not stop.booth or stop.booth.x ~= b.x or stop.booth.y ~= b.y or stop.booth.f ~= b.f) then
			M.applyBooth(stop, b)
		end
	end
end

-- Automatic stops are made lazily; give them their booths as they appear.
local ensure = M.ensureAutoStops
function M.ensureAutoStops()
	local before = #M.stopOrder
	ensure()
	if #M.stopOrder ~= before or M.stopsMoved then
		M.stopsMoved = false
		M.applyBooths()
	end
end

Events.OnInitGlobalModData.Add(function()
	if isClient() then ModData.request("MapToMapBus") end
	M.applyBooths()
end)

-- On a server the booths live in the server's save; it sends them when they
-- change, and on request. Keep the copy and move the stops to their kerbs.
-- Clients can send global mod data too: the server is the only author of
-- booths, so it never takes them from a client.
Events.OnReceiveGlobalModData.Add(function(key, data)
	if key ~= "MapToMapBus" or type(data) ~= "table" then return end
	if isServer() then
		print("[MapToMapBus] ignored booth data sent by a client")
		return
	end
	ModData.add(key, data)
	local ok, err = pcall(M.applyBooths)
	if not ok then print("[MapToMapBus] applying booths from the server: " .. tostring(err)) end
end)

-- Is this world object part of a booth or a parked bus? Returns the stop.
function M.objectStop(obj)
	if not obj or not obj.getSprite then return nil end
	local sprite = obj:getSprite()
	local name = sprite and sprite:getName()
	if not name or name:sub(1, #M.TILE_PREFIX) ~= M.TILE_PREFIX then return nil end
	local md = obj:hasModData() and obj:getModData()
	local id = md and md.MapToMapBus
	return id and M.stops[id] or nil
end

-- The bus bay: the squares the parked bus stands on, from its north-west
-- corner. A bus facing east is 5 x 2 squares, one facing north 2 x 5.
-- Built once per facing and shared: callers only read it.
local bayShapes = {}
function M.busTiles(lineId, facing)
	local key = facing == "N" and "N" or "E"
	local shape = bayShapes[key]
	if shape then return shape end
	local w, h = 5, 2
	if key == "N" then w, h = 2, 5 end
	local parts = {}
	for dy = 0, h - 1 do for dx = 0, w - 1 do table.insert(parts, { dx, dy }) end end
	shape = { w = w, h = h, parts = parts }
	bayShapes[key] = shape
	return shape
end

-- The parked bus is a vehicle (media/scripts/vehicles/M2M_Bus.txt): its skins
-- are the four lines, in this order.
M.BUS_SCRIPT = "Base.M2M_Bus"
M.BUS_SKINS = { SlowHound = 0, DoxsonSprint = 1, Megabust = 2, Trailwaze = 3 }

function M.isBusVehicle(v)
	local ok, name = pcall(function() return v:getScriptName() end)
	return ok and name == M.BUS_SCRIPT
end

-- The stop a parked bus belongs to.
function M.vehicleStop(v)
	if not v or not M.isBusVehicle(v) then return nil end
	local id = v:getModData().MapToMapBus
	return id and M.stops[id] or nil
end

-- Which line's bus should stand at this stop now, if any.
function M.busDue(stop)
	if M.option("ParkedBus", true) == false then return nil end
	for _, lineId in ipairs(M.linesAt(stop)) do
		if M.lineEnabled(lineId) and M.isBoarding(lineId) and #M.destinations(stop, lineId) > 0 then return lineId end
	end
end

-- The stop's bus, if it is standing in its bay (and the bay is loaded here).
function M.busInBay(stop)
	local b = stop and stop.booth
	if not b then return nil end
	local L = M.LAYOUT[b.f]
	local bay = M.busTiles("SlowHound", L.busFacing)
	local bx, by, cell = b.x + L.bus[1], b.y + L.bus[2], getCell()
	for dy = -1, bay.h do
		for dx = -1, bay.w do
			local sq = cell:getGridSquare(bx + dx, by + dy, b.z)
			local v = sq and sq:getVehicleContainer()
			if v and M.vehicleStop(v) == stop then return v end
		end
	end
end

-- Booth tiles can't be sledgehammered. The client's destroy cursor passes them
-- over (MapToMapBus_Client); the action itself completes on the server, so it
-- refuses them there too, whatever a client sends.
local function isBoothTile(obj)
	local sprite = obj and obj.getSprite and obj:getSprite()
	local name = sprite and sprite:getName()
	return name ~= nil and name:sub(1, #M.TILE_PREFIX) == M.TILE_PREFIX
end

local function guardDestroy()
	if not ISDestroyStuffAction or ISDestroyStuffAction.mapToMapBusGuard then return end
	ISDestroyStuffAction.mapToMapBusGuard = true
	local complete, isValid = ISDestroyStuffAction.complete, ISDestroyStuffAction.isValid
	if complete then
		ISDestroyStuffAction.complete = function(self, ...)
			if isBoothTile(self.item) then return false end
			return complete(self, ...)
		end
	end
	if isValid then
		ISDestroyStuffAction.isValid = function(self, ...)
			if isBoothTile(self.item) then return false end
			return isValid(self, ...)
		end
	end
end
if Events then
	if Events.OnGameBoot then Events.OnGameBoot.Add(guardDestroy) end
	if Events.OnServerStarted then Events.OnServerStarted.Add(guardDestroy) end
	if Events.OnGameStart then Events.OnGameStart.Add(guardDestroy) end
end
