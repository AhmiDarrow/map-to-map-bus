-- Map to Map Bus: zone import for a map added to an existing save.
--
-- maptomapbus.ZoneImport (Java) normally reads and registers the zones itself;
-- it calls MapToMapBus_ImportZones below only for a file its reader can't
-- read, and MapToMapBus_RegisterBasement for basements (a Lua API).
-- This runs just before the game indexes zones, for each loaded map with no
-- zones on its cells. On load the game
-- registers objects.lua zones, then map_zone.bin and map_animals.bin replace
-- them with the zones saved last time, so a map added since then loses the
-- kinds that are saved: plain, region, geometry, world-gen, vehicle (parking
-- stalls) and animal zones. This registers those again, the same way vanilla
-- doMapZones (server/metazones/metazoneHandler.lua) does.
-- Kinds that are not saved (mannequins, room tones, water, spawn origins,
-- basements) are registered by vanilla on every load, so after a load they are
-- already there. A map mounted mid-game (live = true) has had no load yet, so
-- they are registered here too, with vanilla's own checks.

-- Kinds vanilla never takes from objects.lua: Build 42 builds them from the biome maps.
local BIOME = {
	Vegitation = true, DeepForest = true, Forest = true, TownZone = true, Farm = true,
	FarmLand = true, TrailerPark = true, Nav = true,
}
-- Kinds vanilla registers on every load (handled below only for a live mount).
local EVERY_LOAD = {
	Basement = true, Mannequin = true, RoomTone = true, SpawnOrigin = true, WaterFlow = true, WaterZone = true,
}

local function needs(v, keys)
	if v.properties == nil then return false end
	for _, k in ipairs(keys) do if v.properties[k] == nil then return false end end
	return true
end

-- The kinds vanilla's metazoneHandler registers at load, the same way.
local function registerEveryLoad(dir, v)
	local w = getWorld()
	if v.type == "Mannequin" then
		if needs(v, {}) then w:registerMannequinZone(v.name, v.type, v.x, v.y, v.z, v.width, v.height, v.properties) end
	elseif v.type == "RoomTone" then
		-- Vanilla ignores room tones in objects.lua; roomtones.lua has them (below).
	elseif v.type == "SpawnOrigin" then
		w:registerSpawnOrigin(v.x, v.y, v.width, v.height, v.properties)
	elseif v.type == "WaterFlow" then
		if needs(v, { "WaterDirection", "WaterSpeed" }) then
			w:registerWaterFlow(v.x, v.y, v.properties.WaterDirection, v.properties.WaterSpeed)
		end
	elseif v.type == "WaterZone" then
		if needs(v, { "WaterGround", "WaterShore" }) then
			w:registerWaterZone(v.x, v.y, v.x + v.width, v.y + v.height,
				v.properties.WaterShore and 1.0 or 0.0, v.properties.WaterGround and 1.0 or 0.0)
		end
	elseif v.type == "Basement" then
		Basements.getAPIv1():registerBasementSpawnLocation(dir, v.name, v.type, v.x, v.y, v.z, v.width, v.height, v.properties)
	end
end

local function register(v)
	if v.type == "Animal" then
		if v.geometry then
			getWorld():getMetaGrid():registerGeometryZone(v.name, v.type, v.z, v.geometry, v.points, v.properties)
		else
			-- On the meta grid: IsoWorld has no registerAnimalZone (vanilla's call fails the same way).
			getWorld():getMetaGrid():registerAnimalZone(v.name, v.type, v.x, v.y, v.z, v.width, v.height, v.properties)
		end
	elseif v.type == "Region" or v.type == "BuildingName" then
		getWorld():registerZone(v.name, v.type, v.x, v.y, v.z, v.width, v.height)
	elseif v.geometry ~= nil then
		if tonumber(v.lineWidth) then
			v.properties = v.properties or {}
			v.properties.LineWidth = v.lineWidth
		end
		getWorld():getMetaGrid():registerGeometryZone(v.name, v.type, v.z, v.geometry, v.points, v.properties)
	elseif v.type == "WorldGen" then
		getWorld():getMetaGrid():registerWorldGenZone(v.name, v.type, v.x, v.y, v.z, v.width, v.height, v.properties)
	else
		local vzone = getWorld():registerVehiclesZone(v.name, v.type, v.x, v.y, v.z, v.width, v.height, v.properties)
		if vzone == nil then
			getWorld():registerZone(v.name, v.type, v.x, v.y, v.z, v.width, v.height)
		end
	end
end

-- Map files fill a global table (objects, regions). It is borrowed for the
-- read and put back as it was, and a broken file costs only its own zones.
local function importFile(file, globalName, dir, live, only)
	if not fileExists(file) then return 0 end
	local saved = _G[globalName]
	_G[globalName] = {}
	local ok, err = pcall(reloadLuaFile, file)
	local list = _G[globalName] or {}
	_G[globalName] = saved
	if not ok then
		print("[MapToMapBus] could not read " .. file .. ": " .. tostring(err))
		return 0
	end
	local n = 0
	for _, v in ipairs(list) do
		local fn = nil
		if only then
			if v.type == only and v.type == "RoomTone" then
				if needs(v, {}) then fn = function() getWorld():registerRoomTone(v.name, v.type, v.x, v.y, v.z, v.width, v.height, v.properties) end end
			elseif v.type == only then
				fn = function() registerEveryLoad(dir, v) end
			end
		elseif EVERY_LOAD[v.type] then
			if live then fn = function() registerEveryLoad(dir, v) end end
		elseif not BIOME[v.type] then
			fn = function() register(v) end
		end
		if fn then
			local done, why = pcall(fn)
			if done then n = n + 1 else print("[MapToMapBus] zone " .. tostring(v.type) .. " in " .. file .. ": " .. tostring(why)) end
		end
	end
	return n
end

-- live: the map was mounted mid-game rather than loaded with the save.
function MapToMapBus_ImportZones(dir, live)
	live = live == true
	local n = importFile("media/maps/" .. dir .. "/objects.lua", "objects", dir, live)
	n = n + importFile("media/maps/" .. dir .. "/regions.lua", "regions", dir, live)
	if live then
		-- What vanilla reads from a map's own files at every load (metazoneHandler).
		n = n + importFile("media/maps/" .. dir .. "/roomtones.lua", "objects", dir, true, "RoomTone")
		n = n + importFile("media/maps/" .. dir .. "/spawnOrigins.lua", "objects", dir, true, "SpawnOrigin")
	end
	-- The game's own duplicate check compares every vehicle zone with every
	-- other; the Java side does the same in one pass.
	if MapToMapBusJava and MapToMapBusJava.dedupeVehicleZones then
		MapToMapBusJava.dedupeVehicleZones()
	else
		getWorld():checkVehiclesZones()
	end
	print("[MapToMapBus] imported " .. n .. " zones for " .. dir .. (live and " (live mount)" or ""))
end

-- A basement spawn location, for the Java importer (live mounts).
function MapToMapBus_RegisterBasement(dir, name, type, x, y, z, w, h, props)
	Basements.getAPIv1():registerBasementSpawnLocation(dir, name, type, x, y, z, w, h, props)
end
