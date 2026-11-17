-- Map to Map Bus: builds each stop's booth and parks the bus beside it.
--
-- A stop gets its booth the first time its ground is loaded around a player.
-- A stop registered with `booth = { x, y, f }` (a spot checked against the map,
-- see tools/review_stops.py) gets it there. Any other stop gets the nearest
-- patch of open outdoor ground (booth, kerb and bus bay) to its point: the
-- booth and kerb off the road, the bay on a street, best of all against a curb.
-- The stop then moves to the booth's kerb. While a line's bus is in, its bus stands in the
-- bay; when the window closes it is taken away. Booth and bus are scenery
-- tiles with no pick-up, scrap or material properties, and the sledgehammer
-- leaves them alone (client/MapToMapBus/MapToMapBus_Client.lua).
if isClient() then return end
require "MapToMapBus/MapToMapBus_Booths"

local M = MapToMapBus
-- Tiles around the stop's own spot: near first, then out to the sandbox Booth
-- search, capped to what is loaded around a player standing at the stop (the
-- chunk map's half width, less the search's own margin).
local function loadedReach()
	local ok, w = pcall(function() return IsoChunkMap.ChunkGridWidth end)
	w = ok and tonumber(w) or 13
	return math.max(12, math.floor(w * 8 / 2) - 8)
end

local function searches()
	local far = math.min(math.max(8, tonumber(M.option("BoothSearchTiles", 40)) or 40), loadedReach())
	return far > 24 and { 24, far } or { far }
end
local NEAR = 70        -- a player this close loads the stop's ground

local function isOurs(obj)
	local sprite = obj:getSprite()
	local name = sprite and sprite:getName()
	return name and name:sub(1, #M.TILE_PREFIX) == M.TILE_PREFIX
end

local function floorName(sq)
	local f = sq:getFloor()
	local s = f and f:getSprite()
	return s and s:getName() or ""
end

local function isStreet(sq)
	local n = floorName(sq)
	return n:find("^blends_street") ~= nil or n:find("^street") ~= nil
end

local function spriteName(obj)
	local sprite = obj:getSprite()
	return sprite and sprite:getName() or ""
end

-- Grass, bushes and weeds may be cleared for a booth.
local function isGreenery(obj)
	if instanceof(obj, "IsoTree") then return false end
	local n = spriteName(obj)
	return n:find("^e_newgrass") or n:find("^vegetation_") or n:find("^blends_grass") or n:find("^d_plants")
		or n:find("^f_bushes") or n:find("^e_newbush")
end

-- Paint on the ground stays: lane lines, curbs, cracks, leaves, overlays.
local function isGroundDecor(obj)
	local n = spriteName(obj)
	return n:find("^street_trafficlines") or n:find("^street_curbs") or n:find("^blends_")
		or n:find("^floors_overlay") or n:find("^overlay_") or n:find("^d_streetcracks") or n:find("^d_generic")
		or n:find("^d_floorleaves")
end

local function isCurb(sq)
	local objs = sq:getObjects()
	for i = 0, objs:size() - 1 do
		if spriteName(objs:get(i)):find("^street_curbs") then return true end
	end
	return false
end

-- Open, dry, outdoor ground with nothing standing on it. `bay` squares may
-- hold a car or someone walking past (the bus waits for them to clear).
local function openGround(sq, z, bay)
	if not sq or sq:getZ() ~= z or not sq:isOutside() then return false end
	local floor = sq:getFloor()
	if not floor or floor:hasProperty(IsoFlagType.water) then return false end
	if not bay and (sq:getVehicleContainer() or sq:getMovingObjects():size() > 0) then return false end
	local objs = sq:getObjects()
	for i = 0, objs:size() - 1 do
		local o = objs:get(i)
		if o ~= floor and not isGreenery(o) and not isGroundDecor(o) and not isOurs(o) then return false end
	end
	return true
end

-- Score a booth at (x, y) facing f, or nil if the ground won't take it.
-- `ground` holds each square's verdict: false (blocked), 1 (open), 2 (street), 3 (street at a curb).
local function scoreSite(ground, stop, x, y, f)
	local L = M.LAYOUT[f]
	local s = L.site
	local onStreet = 0
	for dy = s[2], s[4] do
		local row = ground[y + dy]
		for dx = s[1], s[3] do
			local g = row and row[x + dx]
			if not g then return nil end
			if g >= 2 then onStreet = onStreet + 1 end
		end
	end
	local streets, curb, bus = 0, false, M.busTiles("SlowHound", L.busFacing)
	for _, p in ipairs(bus.parts) do
		local g = ground[y + L.bus[2] + p[2]][x + L.bus[1] + p[1]]
		if g >= 2 then streets = streets + 1 end
		if g == 3 then curb = true end
	end
	local k = L.kerb
	local dx, dy = x + k[1] - stop.x0, y + k[2] - stop.y0
	-- The bus belongs on the street; the booth and kerb don't.
	return math.sqrt(dx * dx + dy * dy) - streets * 4.5 + onStreet * 3 - (curb and 8 or 0)
end

-- Every square the search could look at is loaded: decide now. Otherwise
-- wait (a later minute) rather than pick a worse spot from a partial view.
local function loaded(cell, x, y, z, r)
	return cell:getGridSquare(x - r, y - r, z) and cell:getGridSquare(x + r, y - r, z)
		and cell:getGridSquare(x - r, y + r, z) and cell:getGridSquare(x + r, y + r, z)
end

local function findSite(stop, SEARCH)
	local cell = getCell()
	stop.x0, stop.y0 = stop.x0 or stop.x, stop.y0 or stop.y
	local x0, y0, z = stop.x0, stop.y0, stop.z or 0
	if not loaded(cell, x0, y0, z, SEARCH + 4) then return nil, "wait" end
	-- Look at each square once, then try every placement against that.
	local ground = {}
	for y = y0 - SEARCH - 4, y0 + SEARCH + 4 do
		local row = {}
		ground[y] = row
		for x = x0 - SEARCH - 4, x0 + SEARCH + 4 do
			local sq = cell:getGridSquare(x, y, z)
			row[x] = openGround(sq, z) and (isStreet(sq) and (isCurb(sq) and 3 or 2) or 1) or false
		end
	end
	local best, bestScore
	for y = y0 - SEARCH, y0 + SEARCH do
		for x = x0 - SEARCH, x0 + SEARCH do
			for _, f in ipairs({ "S", "E" }) do
				local sc = scoreSite(ground, stop, x, y, f)
				if sc and (not bestScore or sc < bestScore) then best, bestScore = { x = x, y = y, z = z, f = f }, sc end
			end
		end
	end
	return best
end

local function bayHas(L, dx, dy)
	local bus = M.busTiles("SlowHound", L.busFacing)
	return dx >= L.bus[1] and dx < L.bus[1] + bus.w and dy >= L.bus[2] and dy < L.bus[2] + bus.h
end

-- A registered spot: use it if the ground still takes it. Returns the site,
-- "wait" (not loaded yet, or someone standing on it), or nil (blocked: search).
local function fixedSite(stop)
	local b = stop.boothAt
	local L = b and M.LAYOUT[b.f]
	if not L then return nil end
	local cell, z = getCell(), stop.z or 0
	local s = L.site
	if not (cell:getGridSquare(b.x + s[1], b.y + s[2], z) and cell:getGridSquare(b.x + s[3], b.y + s[4], z)) then
		return nil, "wait"
	end
	for dy = s[2], s[4] do
		for dx = s[1], s[3] do
			local sq = cell:getGridSquare(b.x + dx, b.y + dy, z)
			local bay = bayHas(L, dx, dy)
			if not openGround(sq, z, bay) then
				if sq and not bay and sq:getMovingObjects():size() > 0 and openGround(sq, z, true) then return nil, "wait" end
				print("MapToMapBus: the registered booth spot for " .. stop.id .. " is blocked at "
					.. (b.x + dx) .. "," .. (b.y + dy) .. "; looking nearby instead")
				return nil
			end
		end
	end
	-- Wrecks the map left in the bay go. A car anyone has been in or moved
	-- stays, and the booth waits for it to leave (it is someone's car).
	local wrecks = {}
	for dy = s[2], s[4] do
		for dx = s[1], s[3] do
			local sq = cell:getGridSquare(b.x + dx, b.y + dy, z)
			local v = sq and sq:getVehicleContainer()
			if v then
				local used = true
				pcall(function() used = v:isPreviouslyEntered() or v:isPreviouslyMoved() end)
				local empty = not v:getDriver()
				for i = 0, v:getMaxPassengers() - 1 do if v:getCharacter(i) then empty = false end end
				if used or not empty then return nil, "wait" end
				wrecks[v] = true
			end
		end
	end
	for v in pairs(wrecks) do pcall(function() v:permanentlyRemove() end) end
	return { x = b.x, y = b.y, z = z, f = b.f }
end

local function addObject(sq, sprite, stopId)
	-- Clear greenery first: a bush through a bus looks wrong.
	local objs = sq:getObjects()
	for i = objs:size() - 1, 0, -1 do
		local o = objs:get(i)
		if o ~= sq:getFloor() and isGreenery(o) then
			if isServer() then sq:transmitRemoveItemFromSquare(o) else sq:RemoveTileObject(o) end
		end
	end
	local obj = IsoObject.new(getCell(), sq, sprite)
	obj:getModData().MapToMapBus = stopId
	if isServer() then sq:transmitAddObjectToSquare(obj, -1) else sq:AddTileObject(obj) end
	sq:RecalcAllWithNeighbours(true)
	return obj
end

local function removeAt(cell, x, y, z, w, h, stopId)
	for dy = 0, h - 1 do
		for dx = 0, w - 1 do
			local sq = cell:getGridSquare(x + dx, y + dy, z)
			if sq then
				local objs = sq:getObjects()
				for i = objs:size() - 1, 0, -1 do
					local o = objs:get(i)
					if isOurs(o) and o:getModData().MapToMapBus == stopId then
						if isServer() then sq:transmitRemoveItemFromSquare(o) else sq:RemoveTileObject(o) end
					end
				end
				sq:RecalcAllWithNeighbours(true)
			end
		end
	end
end

local function hasTile(sq, sprite, stopId)
	local objs = sq:getObjects()
	for i = 0, objs:size() - 1 do
		local o = objs:get(i)
		if spriteName(o) == sprite and o:hasModData() and o:getModData().MapToMapBus == stopId then return true end
	end
	return false
end

local function place(tiles, x, y, z, stopId)
	local cell = getCell()
	for _, p in ipairs(tiles.parts) do
		local sq = cell:getGridSquare(x + p[1], y + p[2], z)
		if sq and not hasTile(sq, p[3], stopId) then addObject(sq, p[3], stopId) end
	end
end

local function allLoaded(cell, x, y, z, w, h)
	return cell:getGridSquare(x, y, z) and cell:getGridSquare(x + w - 1, y + h - 1, z)
end

local function buildBooth(stop)
	local site, why
	if stop.boothAt and not stop.boothAtFailed then
		site, why = fixedSite(stop)
		if not site and why == "wait" then return end
		if not site then stop.boothAtFailed = true end
	end
	if not site then
		stop.searched = stop.searched or {}
		for _, r in ipairs(searches()) do
			if not stop.searched[r] then
				site, why = findSite(stop, r)
				if site or why == "wait" then break end
				stop.searched[r] = true   -- looked everywhere this far: don't scan it again
			end
		end
	end
	if not site then
		if why ~= "wait" then stop.noBooth = true end
		return
	end
	if not getSprite(M.Tiles.booth[site.f].parts[1][3]) then return end -- tiles not loaded
	place(M.Tiles.booth[site.f], site.x, site.y, site.z, stop.id)
	M.siteData().booths[stop.id] = site
	M.applyBooth(stop, site)
	if isServer() then ModData.transmit("MapToMapBus") end
	print("MapToMapBus: booth for " .. stop.id .. " at " .. site.x .. "," .. site.y .. " facing " .. site.f)
end

-- Which line's bus should stand at this stop now, if any.
local function busDue(stop)
	for _, lineId in ipairs(M.linesAt(stop)) do
		if M.lineEnabled(lineId) and M.isBoarding(lineId) and #M.destinations(stop, lineId) > 0 then return lineId end
	end
end

local function horn(sq)
	if M.option("BusHorn", true) == false then return end
	if isServer() then
		sendServerCommand(M.MOD_ID, "horn", { x = sq:getX(), y = sq:getY(), z = sq:getZ() })
	else
		pcall(function() getSoundManager():PlayWorldSound("VehicleHornVan", sq, 0, 40, 1.0, false) end)
	end
	-- A horn carries: the dead hear it too (sandbox Horn draws zombies, in tiles).
	local r = tonumber(M.option("HornZombieRadius", 30)) or 30
	if r > 0 then pcall(function() addSound(nil, sq:getX(), sq:getY(), sq:getZ(), r, r) end) end
end

local function updateBus(stop)
	local b = stop.booth
	local L = M.LAYOUT[b.f]
	local data = M.siteData()
	local parked = data.buses[stop.id]
	local due = M.option("ParkedBus", true) ~= false and busDue(stop) or nil
	if (parked and parked.line == due) or (not parked and not due) then return end
	local cell = getCell()
	local bx, by = b.x + L.bus[1], b.y + L.bus[2]
	local tiles = M.busTiles(due or "SlowHound", L.busFacing)
	if parked then
		local old = M.busTiles(parked.line, parked.f or L.busFacing)
		local px, py, pz = parked.x or bx, parked.y or by, parked.z or b.z
		if not allLoaded(cell, px, py, pz, old.w, old.h) then return end
		removeAt(cell, px, py, pz, old.w, old.h, stop.id)
		data.buses[stop.id] = nil
		if isServer() then ModData.transmit("MapToMapBus") end
	end
	if due then
		if not allLoaded(cell, bx, by, b.z, tiles.w, tiles.h) then return end
		-- Wait for the bay to clear (a zombie, a parked car, the player).
		for _, p in ipairs(tiles.parts) do
			local sq = cell:getGridSquare(bx + p[1], by + p[2], b.z)
			if not sq or sq:getVehicleContainer() or sq:getMovingObjects():size() > 0 then return end
		end
		place(tiles, bx, by, b.z, stop.id)
		data.buses[stop.id] = { line = due, x = bx, y = by, z = b.z, f = L.busFacing }
		horn(cell:getGridSquare(bx + 2, by + 1, b.z) or cell:getGridSquare(bx, by, b.z))
		if isServer() then ModData.transmit("MapToMapBus") end
	end
end

local function nearPlayer(stop)
	local players = isServer() and getOnlinePlayers() or nil
	local function close(p)
		return p and p:getZ() == (stop.z or 0) and math.abs(p:getX() - stop.x) < NEAR and math.abs(p:getY() - stop.y) < NEAR
	end
	if players then
		for i = 0, players:size() - 1 do if close(players:get(i)) then return true end end
		return false
	end
	for i = 0, getNumActivePlayers() - 1 do if close(getSpecificPlayer(i)) then return true end end
	return false
end

local function update()
	if not M.enabled() then return end
	M.ensureAutoStops()
	M.applyBooths()
	local maps = M.loadedMaps()
	for _, id in ipairs(M.stopOrder) do
		local stop = M.stops[id]
		if M.stopLoaded(stop, maps) and nearPlayer(stop) then
			if not stop.booth and not stop.noBooth and M.option("Booths", true) ~= false then
				local ok, err = pcall(buildBooth, stop)
				if not ok then stop.noBooth = true; print("MapToMapBus: booth for " .. id .. " failed: " .. tostring(err)) end
			end
			if stop.booth then
				local ok, err = pcall(updateBus, stop)
				if not ok then print("MapToMapBus: bus at " .. id .. " failed: " .. tostring(err)) end
			end
		end
	end
end

Events.EveryOneMinute.Add(update)
