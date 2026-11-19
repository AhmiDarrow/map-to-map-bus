-- Map to Map Bus: maps moved apart (see java/src/maptomapbus/Relocate.java).
--
-- When two worlds would share cells, the Java side moves the later one to
-- free ground: its cells, world map, map images and streets. This moves the
-- parts the game reads through Lua, as it reads them: objects.lua zones,
-- spawn points and regions.lua of a moved map folder. And the bus stops that
-- map makers registered with addStop, which are given where the author put them.
--
-- Other mods with spots of their own on a map can ask how far it moved:
--   local dx, dy = MapToMapBus.shiftOf("Map Folder Name")   -- tiles; 0, 0 if it did not move

require "MapToMapBus/MapToMapBus_Core"

local M = MapToMapBus

-- Old-style spawn points (worldX/worldY plus posX/posY) count in 300-tile cells.
local OLD_CELL = 300

function M.shiftOf(dir)
	local J = MapToMapBusJava
	if not dir or not J or not J.shiftX then return 0, 0 end
	local okx, dx = pcall(J.shiftX, dir)
	local oky, dy = pcall(J.shiftY, dir)
	return (okx and tonumber(dx)) or 0, (oky and tonumber(dy)) or 0
end

local function dirOf(file)
	if type(file) ~= "string" then return nil end
	return file:gsub("\\", "/"):match("media/maps/([^/]+)/[^/]+$")
end

local function shiftPoints(points, dx, dy)
	if type(points) ~= "table" then return end
	for i = 1, #points - 1, 2 do
		points[i] = (tonumber(points[i]) or 0) + dx
		points[i + 1] = (tonumber(points[i + 1]) or 0) + dy
	end
end

-- objects.lua: global objects = { { x, y, ... } or { geometry, points = { x1, y1, ... } } }
function M.shiftZones(list, dx, dy)
	if type(list) ~= "table" then return end
	for _, v in ipairs(list) do
		if type(v) == "table" then
			if tonumber(v.x) then v.x = v.x + dx end
			if tonumber(v.y) then v.y = v.y + dy end
			shiftPoints(v.points, dx, dy)
		end
	end
end

local function shiftSpawnList(byProfession, dx, dy)
	if type(byProfession) ~= "table" then return byProfession end
	for _, list in pairs(byProfession) do
		if type(list) == "table" then
			for _, p in ipairs(list) do
				if type(p) == "table" and tonumber(p.posX) and tonumber(p.posY) then
					local x, y = tonumber(p.posX), tonumber(p.posY)
					if tonumber(p.worldX) and tonumber(p.worldY) then
						x = tonumber(p.worldX) * OLD_CELL + x
						y = tonumber(p.worldY) * OLD_CELL + y
						p.worldX, p.worldY = nil, nil
					end
					p.posX, p.posY = x + dx, y + dy
				end
			end
		end
	end
	return byProfession
end

-- A spawn file sets the global SpawnPoints; wrap it so its points come back moved.
function M.wrapSpawnPoints(fn, dx, dy)
	return function(...)
		return shiftSpawnList(fn(...), dx, dy)
	end
end

-- After the game's Lua reads a file of a moved map folder.
function M.afterMapFile(file)
	local dir = dirOf(file)
	if not dir then return end
	local dx, dy = M.shiftOf(dir)
	if dx == 0 and dy == 0 then return end
	local name = file:gsub("\\", "/"):match("([^/]+)$")
	if name == "objects.lua" or name == "roomtones.lua" or name == "spawnOrigins.lua" then
		-- vanilla reads all three into the global objects
		M.shiftZones(objects, dx, dy)
	elseif name == "regions.lua" then
		M.shiftZones(regions, dx, dy)
	elseif name == "spawnpoints.lua" and type(SpawnPoints) == "function" then
		SpawnPoints = M.wrapSpawnPoints(SpawnPoints, dx, dy)
	end
end

-- The game's Lua reads map files with reloadLuaFile (and reloadServerLuaFile on
-- a server); both are looked up when called, so wrapping them here reaches it.
local function wrapLoader(name)
	local orig = _G[name]
	if type(orig) ~= "function" or M["orig_" .. name] then return end
	M["orig_" .. name] = orig
	_G[name] = function(file, ...)
		local r = { orig(file, ...) }
		local ok, err = pcall(M.afterMapFile, file)
		if not ok then print("[MapToMapBus] moving " .. tostring(file) .. ": " .. tostring(err)) end
		return unpack(r)
	end
end
wrapLoader("reloadLuaFile")
wrapLoader("reloadServerLuaFile")

-- Stops registered by map makers are given where the author put them; put
-- them (and their booth spots) where the map is now. Automatic stops come
-- from spawn points, which are already moved. Sets M.stopsMoved when a stop moved.
function M.placeStops()
	local cache = {}
	for _, id in ipairs(M.stopOrder) do
		local s = M.stops[id]
		if s and not s.auto then
			local c = cache[s.map]
			if not c then
				local dx, dy = M.shiftOf(s.map)
				c = { dx, dy }
				cache[s.map] = c
			end
			-- authorX/Y: where the map maker put it. The stop's spot is x0/y0 once a
			-- booth has set x/y beside it (MapToMapBus_Booths), else x/y.
			local spotX, spotY = s.x0 or s.x, s.y0 or s.y
			s.authorX, s.authorY = s.authorX or spotX, s.authorY or spotY
			local nx, ny = s.authorX + c[1], s.authorY + c[2]
			if spotX ~= nx or spotY ~= ny then
				if s.booth then
					-- x/y are on the booth's kerb, saved in moved coordinates: only the spot moves
					s.x0, s.y0 = nx, ny
				else
					s.x, s.y = s.x + (nx - spotX), s.y + (ny - spotY)
					if s.x0 then s.x0, s.y0 = nx, ny end
				end
				M.stopsMoved = true
				M.stopGen = (M.stopGen or 0) + 1
			end
			local b = s.boothAt
			if b and b.x and b.y then
				b.authorX, b.authorY = b.authorX or b.x, b.authorY or b.y
				b.x, b.y = b.authorX + c[1], b.authorY + c[2]
			end
		end
	end
end

-- Once the game has booted, have the Java side make sure all its patches are
-- in (some game classes load before they can be patched; see PatchFix.java).
if Events and Events.OnGameBoot then
	Events.OnGameBoot.Add(function()
		local J = MapToMapBusJava
		if J and J.bootDone then pcall(J.bootDone) end
	end)
end
