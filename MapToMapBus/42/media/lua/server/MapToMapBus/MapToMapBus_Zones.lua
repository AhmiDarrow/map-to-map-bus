-- Map to Map Bus: zone import for a map added to an existing save.
--
-- Called from Java (maptomapbus.ZoneImport) just before the game indexes
-- zones, for each loaded map with no zones on its cells. On load the game
-- registers objects.lua zones, then map_zone.bin and map_animals.bin replace
-- them with the zones saved last time, so a map added since then loses the
-- kinds that are saved: plain, region, geometry, world-gen, vehicle (parking
-- stalls) and animal zones. This registers those again, the same way vanilla
-- doMapZones (server/metazones/metazoneHandler.lua) does. Kinds that are not
-- saved (mannequins, room tones, water, spawn origins, basements) were
-- registered by vanilla on this load and are left alone.

-- Kinds vanilla never takes from objects.lua (Build 42 builds them from the
-- biome maps), and kinds that survive a load.
local SKIP = {
	Vegitation = true, DeepForest = true, Forest = true, TownZone = true, Farm = true,
	FarmLand = true, TrailerPark = true, Nav = true,
	Basement = true, Mannequin = true, RoomTone = true, SpawnOrigin = true,
	WaterFlow = true, WaterZone = true,
}

local function register(v)
	if v.type == "Animal" then
		if v.geometry then
			getWorld():getMetaGrid():registerGeometryZone(v.name, v.type, v.z, v.geometry, v.points, v.properties)
		else
			getWorld():registerAnimalZone(v.name, v.type, v.x, v.y, v.z, v.width, v.height, v.properties)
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

local function importFile(file, globalName)
	if not fileExists(file) then return 0 end
	_G[globalName] = {}
	reloadLuaFile(file)
	local n = 0
	for _, v in ipairs(_G[globalName] or {}) do
		if not SKIP[v.type] then
			local ok, err = pcall(register, v)
			if ok then n = n + 1 else print("[MapToMapBus] zone " .. tostring(v.type) .. " in " .. file .. ": " .. tostring(err)) end
		end
		table.wipe(v)
	end
	table.wipe(_G[globalName])
	return n
end

function MapToMapBus_ImportZones(dir)
	local n = importFile("media/maps/" .. dir .. "/objects.lua", "objects")
	n = n + importFile("media/maps/" .. dir .. "/regions.lua", "regions")
	getWorld():checkVehiclesZones()
	print("[MapToMapBus] imported " .. n .. " saved-kind zones for " .. dir)
end
