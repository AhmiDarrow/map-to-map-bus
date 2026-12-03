-- Map to Map Bus: builds each stop's booth and parks the bus beside it.
--
-- A stop gets its booth the moment its ground first loads (the game's
-- LoadGridsquare event), and keeps it: it is saved with the world.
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
-- A player this close: the timetable tends the stop (sandbox StopTendTiles).
local function near() return tonumber(M.option("StopTendTiles", 70)) or 70 end

local function logOnce(stop, key, text)
	stop.logged = stop.logged or {}
	if stop.logged[key] then return end
	stop.logged[key] = true
	print("[MapToMapBus] " .. text)
end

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

-- Sprite names classified once each (the booth search looks at thousands of
-- squares, mostly the same few dozen sprites).
local greeneryName, decorName = {}, {}

-- Grass, bushes and weeds may be cleared for a booth.
local function isGreenery(obj)
	if instanceof(obj, "IsoTree") then return false end
	local n = spriteName(obj)
	local v = greeneryName[n]
	if v == nil then
		v = (n:find("^e_newgrass") or n:find("^vegetation_") or n:find("^blends_grass") or n:find("^d_plants")
			or n:find("^f_bushes") or n:find("^e_newbush")) and not n:find("^vegetation_farming") and true or false
		greeneryName[n] = v
	end
	return v
end

-- Paint on the ground stays: lane lines, curbs, cracks, leaves, overlays.
local function isGroundDecor(obj)
	local n = spriteName(obj)
	local v = decorName[n]
	if v == nil then
		v = (n:find("^street_trafficlines") or n:find("^street_curbs") or n:find("^blends_")
			or n:find("^floors_overlay") or n:find("^overlay_") or n:find("^d_streetcracks") or n:find("^d_generic")
			or n:find("^d_floorleaves")) and true or false
		decorName[n] = v
	end
	return v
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
-- A booth tile counts as open only if it is this stop's own (stopId), so one
-- stop's booth never goes up on another's.
local function openGround(sq, z, bay, stopId)
	if not sq or sq:getZ() ~= z or not sq:isOutside() then return false end
	local floor = sq:getFloor()
	if not floor or floor:hasProperty(IsoFlagType.water) then return false end
	if not bay and (sq:getVehicleContainer() or sq:getMovingObjects():size() > 0) then return false end
	local objs = sq:getObjects()
	for i = 0, objs:size() - 1 do
		local o = objs:get(i)
		if o ~= floor and not isGreenery(o) and not isGroundDecor(o)
				and not (stopId and isOurs(o) and o:getModData().MapToMapBus == stopId) then
			return false
		end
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
			row[x] = openGround(sq, z, false, stop.id) and (isStreet(sq) and (isCurb(sq) and 3 or 2) or 1) or false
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
			-- A rider can land on the non-solid kerb before the booth is placed.
			local canBeOccupied = bayHas(L, dx, dy) or (dx == L.kerb[1] and dy == L.kerb[2])
			if not openGround(sq, z, canBeOccupied, stop.id) then
				if sq and not canBeOccupied and sq:getMovingObjects():size() > 0 and openGround(sq, z, true, stop.id) then return nil, "wait" end
				print("[MapToMapBus] the registered booth spot for " .. stop.id .. " is blocked at "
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
				-- Things left in it (a trunk used as storage): it is someone's too.
				pcall(function()
					for i = 0, v:getPartCount() - 1 do
						local c = v:getPartByIndex(i):getItemContainer()
						if c and not c:isEmpty() then used = true end
					end
				end)
				local empty = not v:getDriver()
				for i = 0, v:getMaxPassengers() - 1 do if v:getCharacter(i) then empty = false end end
				if used or not empty then return nil, "wait" end
				wrecks[v] = true
			end
		end
	end
	for v in pairs(wrecks) do
		local name = "a car"
		pcall(function() name = v:getScriptName() end)
		print("[MapToMapBus] cleared " .. tostring(name) .. " (an untouched wreck) from the bus bay at " .. stop.id)
		pcall(function() v:permanentlyRemove() end)
	end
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
		if why ~= "wait" then
			stop.noBooth = true
			print("[MapToMapBus] no open ground for a booth near " .. stop.id .. " (" .. stop.x0 .. "," .. stop.y0
				.. "); it is served anywhere within Stop size of its spot, with no parked bus")
		end
		return
	end
	if not getSprite(M.Tiles.booth[site.f].parts[1][3]) then
		logOnce(stop, "tiles", "the booth tiles (MapToMapBus.pack) aren't loaded: no booth at " .. stop.id)
		return
	end
	place(M.Tiles.booth[site.f], site.x, site.y, site.z, stop.id)
	M.siteData().booths[stop.id] = site
	M.applyBooth(stop, site)
	if isServer() then ModData.transmit("MapToMapBus") end
	print("[MapToMapBus] booth for " .. stop.id .. " at " .. site.x .. "," .. site.y .. " facing " .. site.f)
end


local function horn(sq)
	if M.option("BusHorn", true) == false then return end
	if isServer() then
		sendServerCommand(M.MOD_ID, "horn", { x = sq:getX(), y = sq:getY(), z = sq:getZ() })
	else
		M.honk(sq:getX(), sq:getY(), sq:getZ())
	end
	-- A horn carries: the dead hear it too (sandbox Horn draws zombies, in tiles).
	local r = tonumber(M.option("HornZombieRadius", 30)) or 30
	if r > 0 then pcall(function() addSound(nil, sq:getX(), sq:getY(), sq:getZ(), r, r) end) end
end

-- The bus honks that it has arrived as a rider's ride screen lifts: beep beep
-- from its bay (or the stop, if it isn't in), and the dead hear it. The
-- rider's arrival grace is their head start.
local findBusFn   -- set once findBus is defined below
function M.arrivalHorn(stopId)
	local stop = M.stops[stopId]
	if not stop then return end
	local sq
	local v = findBusFn and findBusFn(stopId)
	if v then pcall(function() sq = v:getSquare() end) end
	if not sq then
		local b = stop.booth
		sq = getCell():getGridSquare((b and b.x) or stop.x, (b and b.y) or stop.y, stop.z or 0)
	end
	if sq then horn(sq) end
end

-- The parked bus: a vehicle (Base.M2M_Bus, a prop with no seats, engine,
-- doors or tank: nobody can get in, drive it, loot it or tow it). It is put
-- in the bay when its line's bus is in and taken away when it leaves. A bus
-- found with no record (a save made while it was in, loaded after it left)
-- is taken away when it appears.

-- A stop's bus: the one we spawned or saw load, else whatever stands in its
-- bay. (The cell's vehicle list is a set in B42; it can't be indexed from Lua.)
M.parkedBuses = M.parkedBuses or {}

local function findBus(stopId)
	local v = M.parkedBuses[stopId]
	if v then
		local gone = true
		pcall(function() gone = v:isRemovedFromWorld() end)
		if not gone then return v end
		M.parkedBuses[stopId] = nil
	end
	local stop, parked = M.stops[stopId], ModData.exists("MapToMapBus") and M.siteData().buses[stopId]
	local b = stop and stop.booth
	if not b then return nil end
	local L = M.LAYOUT[b.f]
	local bay = M.busTiles("SlowHound", L.busFacing)
	local bx, by = b.x + L.bus[1], b.y + L.bus[2]
	for dy = -1, bay.h do
		for dx = -1, bay.w do
			local sq = getCell():getGridSquare(bx + dx, by + dy, b.z)
			local c = sq and sq:getVehicleContainer()
			if c and M.isBusVehicle(c) and c:getModData().MapToMapBus == stopId then
				M.parkedBuses[stopId] = c
				return c
			end
		end
	end
end
findBusFn = findBus   -- for M.arrivalHorn, defined above it

local function removeBus(v)
	if not v then return end
	local id = v:getModData().MapToMapBus
	if id and M.parkedBuses[id] == v then M.parkedBuses[id] = nil end
	print("[MapToMapBus] bus at " .. tostring(id) .. " leaves")
	pcall(function() v:permanentlyRemove() end)
end

local spawning = false
local function spawnBus(stop, lineId, cx, cy, z, facing)
	local sq = getCell():getGridSquare(math.floor(cx), math.floor(cy), z)
	if not sq then return nil end
	local dir = IsoDirections[facing]
	spawning = true
	local ok, v = pcall(addVehicleDebug, M.BUS_SCRIPT, dir, M.BUS_SKINS[lineId] or 0, sq)
	spawning = false
	if not ok or not v or v:getId() == -1 then
		logOnce(stop, "spawn", "the bus for " .. stop.id .. " couldn't be put in its bay")
		return nil
	end
	local md = v:getModData()
	md.MapToMapBus, md.MapToMapBusLine = stop.id, lineId
	M.parkedBuses[stop.id] = v
	pcall(function()
		local yaw = (dir:toAngleDegrees() + 180) % 360
		v:setAngles(0, yaw + 5, 0)   -- the game skips a turn under a degree; go past and back
		v:setAngles(0, yaw, 0)
	end)
	pcall(function() v:setRust(0) end)
	print("[MapToMapBus] " .. lineId .. " bus parked at " .. stop.id)
	return v
end

local stale = {}
Events.OnSpawnVehicleEnd.Add(function(v)
	if spawning or not M.isBusVehicle(v) then return end
	table.insert(stale, v)
end)
Events.OnTick.Add(function()
	if #stale == 0 then return end
	local list = stale
	stale = {}
	for _, v in ipairs(list) do
		local id = v:getModData().MapToMapBus
		local parked = id and ModData.exists("MapToMapBus") and M.siteData().buses[id]
		local known = id and M.parkedBuses[id]
		if known and known ~= v then
			local gone = true
			pcall(function() gone = known:isRemovedFromWorld() end)
			if gone then known = nil end
		end
		if not M.enabled() or not parked or parked.line ~= v:getModData().MapToMapBusLine or (known and known ~= v) then
			removeBus(v)
		else
			M.parkedBuses[id] = v   -- a bus from the save, still in: this is its vehicle
		end
	end
end)

-- The trophy on the ram is part of the bus's model (tools/make_bus_model.py).

local function isZombie(o)
	local ok, yes = pcall(function() return instanceof(o, "IsoZombie") end)
	return ok and yes
end

-- Is the bay free for a bus? A car, a player or (unless clearBay) a zombie in
-- it says no. With clearBay, the zombies in it come back to be taken away.
local function bayFree(cell, bx, by, z, bay, clearBay)
	local doomed = {}
	for _, p in ipairs(bay.parts) do
		local sq = cell:getGridSquare(bx + p[1], by + p[2], z)
		-- (openGround with bay: a car or someone in it is checked below)
		if not sq or sq:getVehicleContainer() or not openGround(sq, z, true) then return false end
		local movers = sq:getMovingObjects()
		for i = 0, movers:size() - 1 do
			local o = movers:get(i)
			if not (clearBay and isZombie(o)) then return false end
			table.insert(doomed, o)
		end
	end
	return true, doomed
end

local function updateBus(stop, minute, clearBay)
	local b = stop.booth
	local L = M.LAYOUT[b.f]
	local data = M.siteData()
	local parked = data.buses[stop.id]
	local due = (M.departingLine and M.departingLine(stop.id)) or M.busDue(stop)
	local cell = getCell()
	local bx, by = b.x + L.bus[1], b.y + L.bus[2]
	local bay = M.busTiles(due or "SlowHound", L.busFacing)
	if parked and parked.line == due then
		-- Still in. If its vehicle went missing (removed by hand, a crash),
		-- put it back after it has been missing for two game minutes.
		if allLoaded(cell, bx, by, b.z, bay.w, bay.h) and not findBus(stop.id) then
			if not minute then return end
			parked.missing = (parked.missing or 0) + 1
			-- Back only into a free bay (not onto a car or a player standing in it).
			if parked.missing >= 2 and bayFree(cell, bx, by, b.z, bay, false) then
				parked.missing = nil
				-- (records from older versions have no centre)
				local cx, cy = parked.cx or (bx + bay.w / 2), parked.cy or (by + bay.h / 2)
				spawnBus(stop, due, cx, cy, parked.z or b.z, parked.f or L.busFacing)
			end
		else
			parked.missing = nil
		end
		return
	end
	if not parked and not due then return end
	if parked then
		removeBus(findBus(stop.id))   -- if its ground isn't loaded, it goes when it next appears
		data.buses[stop.id] = nil
		if isServer() then ModData.transmit("MapToMapBus") end
	end
	if due then
		if not allLoaded(cell, bx, by, b.z, bay.w, bay.h) then return end
		-- Wait for the bay to clear (a zombie, a parked car, the player). For a
		-- rider arriving, the zombies in it are taken away (scattered by the bus).
		local free, doomed = bayFree(cell, bx, by, b.z, bay, clearBay)
		if not free then return end
		if #doomed > 0 then
			for _, zed in ipairs(doomed) do
				if M.removeZombie then M.removeZombie(zed) else
					pcall(function() zed:removeFromWorld() end)
					pcall(function() zed:removeFromSquare() end)
				end
			end
			print("[MapToMapBus] cleared " .. #doomed .. " zombie(s) from the bus bay at " .. stop.id .. " for an arriving rider")
		end
		local cx, cy = bx + bay.w / 2, by + bay.h / 2
		local record = { line = due, x = bx, y = by, z = b.z, f = L.busFacing }
		data.buses[stop.id] = record   -- before the spawn, so the new bus isn't taken for a stale one
		local v = spawnBus(stop, due, cx, cy, b.z, L.busFacing)
		if not v then data.buses[stop.id] = nil return end
		record.cx, record.cy = v:getX(), v:getY()
		-- The horn only for a bus pulling in on its timetable: one parked because a
		-- rider is arriving pulls in quietly (the horn draws the dead to them).
		if minute then horn(cell:getGridSquare(math.floor(cx), math.floor(cy), b.z) or cell:getGridSquare(bx, by, b.z)) end
		if isServer() then ModData.transmit("MapToMapBus") end
	end
end

local function nearPlayer(stop)
	local players = isServer() and getOnlinePlayers() or nil
	local function close(p)
		local r = near()
		return p and p:getZ() == (stop.z or 0) and math.abs(p:getX() - stop.x) < r and math.abs(p:getY() - stop.y) < r
	end
	if players then
		for i = 0, players:size() - 1 do if close(players:get(i)) then return true end end
		return false
	end
	for i = 0, getNumActivePlayers() - 1 do if close(getSpecificPlayer(i)) then return true end end
	return false
end

-- Is the stop's ground in (its spot's and its booth spot's squares loaded)?
-- Then its booth and bus can go in with nobody near yet: at a server's start
-- for the stop players spawn at, and before an arriving rider's game shows
-- them there. Waiting for a player to be seen near would put both in after the
-- player had already loaded in.
local function groundIn(stop)
	local cell = getCell()
	if not cell then return false end
	local z = stop.z or 0
	if not cell:getGridSquare(stop.x0 or stop.x, stop.y0 or stop.y, z) then return false end
	local b = stop.booth or stop.boothAt
	if b and b.x and b.y and not cell:getGridSquare(b.x, b.y, z) then return false end
	return true
end

local function updateStop(stop, minute, clearBay)
	if not stop.booth and not stop.noBooth and M.option("Booths", true) ~= false then
		local ok, err = pcall(buildBooth, stop)
		if not ok then stop.noBooth = true; logOnce(stop, "booth", "booth for " .. stop.id .. " failed: " .. tostring(err)) end
	end
	if stop.booth then
		local ok, err = pcall(updateBus, stop, minute, clearBay)
		if not ok then logOnce(stop, "bus", "bus at " .. stop.id .. " failed: " .. tostring(err)) end
	end
end

local function update()
	if not M.enabled() then
		if not ModData.exists("MapToMapBus") then return end
		local buses = M.siteData().buses
		local changed = false
		for id in pairs(buses) do
			removeBus(findBus(id))
			buses[id] = nil
			changed = true
		end
		if changed and isServer() then ModData.transmit("MapToMapBus") end
		return
	end
	M.ensureAutoStops()
	M.applyBooths()
	local maps = M.loadedMaps()
	for _, id in ipairs(M.stopOrder) do
		local stop = M.stops[id]
		if M.stopLoaded(stop, maps) and nearPlayer(stop) then updateStop(stop, true) end
	end
end

Events.EveryOneMinute.Add(update)

-- A stop whose ground just loaded, or a rider about to arrive: it is looked at
-- several times a second (not once a game minute) until its booth stands and
-- its bus, if one is due, is in. Gives up after 60 s (a ride's destination: the
-- whole ride; an arrival's bus bay is cleared of zombies rather than waited on).
-- (PZ's Lua has no next(): a count says whether any stop is hurried.)
local hurried, hurriedCount = {}, 0
local arriving = {}
local loadErr = false

local function nowMs()
	local ok, ms = pcall(getTimestampMs)
	return ok and ms or 0
end

-- forMs: how long to keep at it (default 60 s). A ride's destination is hurried
-- from the moment the bus leaves, for the whole ride and its loading (sandbox StopReadySeconds),
-- so its booth and bus are in before the ride screen lifts.
function M.rideHurryMs() return (tonumber(M.option("StopReadySeconds", 180)) or 180) * 1000 end
function M.hurryStop(id, forArrival, forMs)
	if not M.stops[id] then return end
	local untilMs = nowMs() + (forMs or (tonumber(M.option("StopLoadSeconds", 60)) or 60) * 1000)
	if not hurried[id] then hurriedCount = hurriedCount + 1
	elseif hurried[id] > untilMs then untilMs = hurried[id] end
	hurried[id] = untilMs
	if forArrival then arriving[id] = true end
end

-- Stops by the 8x8 chunk of their spot (or booth), so a loading square finds
-- its stop at a glance. Rebuilt when the stop list changes.
local chunkStops, chunkCount = {}, -1
local function chunkKey(x, y) return math.floor(x / 8) * 100000 + math.floor(y / 8) end
local function indexStops()
	chunkStops, chunkCount = {}, #M.stopOrder
	for _, id in ipairs(M.stopOrder) do
		local stop = M.stops[id]
		local b = stop.booth or stop.boothAt
		local x, y = (b and b.x) or stop.x0 or stop.x, (b and b.y) or stop.y0 or stop.y
		if x and y then
			local k = chunkKey(x, y)
			chunkStops[k] = chunkStops[k] or {}
			table.insert(chunkStops[k], id)
		end
	end
end
M.indexStopChunks = indexStops

-- A square loads: if it is a stop's, hurry that stop (its booth goes up, its
-- bus parks, as soon as the ground round it is in).
-- (Only noted here; the booth work itself runs on the next ticks, once the
-- game is running and the ground round it is in.)
local chunkGen = -1
local function onSquareLoad(sq)
	if chunkCount ~= #M.stopOrder or chunkGen ~= (M.stopGen or 0) then
		indexStops()
		chunkGen = M.stopGen or 0
	end
	local ids = chunkStops[chunkKey(sq:getX(), sq:getY())]
	if not ids then return end
	for _, id in ipairs(ids) do
		if not hurried[id] then
			local stop = M.stops[id]
			if stop and not stop.noBooth and (not stop.booth or M.busDue(stop)) then
				if not stop.loggedLoad then
					stop.loggedLoad = true
					print("[MapToMapBus] ground for " .. id .. " loaded: booth and bus going in")
				end
				M.hurryStop(id)
			end
		end
	end
end
Events.LoadGridsquare.Add(function(sq)
	if not M.enabled() then return end
	local ok, err = pcall(onSquareLoad, sq)
	if not ok and not loadErr then
		loadErr = true
		print("[MapToMapBus] square load: " .. tostring(err))
	end
end)

local hurryTick = 0
Events.OnTick.Add(function()
	if hurriedCount <= 0 then return end
	hurryTick = hurryTick + 1
	if hurryTick % 10 ~= 0 then return end
	if not M.enabled() then hurried, hurriedCount, arriving = {}, 0, {} return end
	local ok, err = pcall(function()
		local now, maps = nowMs(), M.loadedMaps()
		for id, untilMs in pairs(hurried) do
			local stop = M.stops[id]
			if not stop or now > untilMs then
				hurried[id], hurriedCount, arriving[id] = nil, hurriedCount - 1, nil
			elseif M.stopLoaded(stop, maps) and (groundIn(stop) or nearPlayer(stop)) then
				updateStop(stop, false, arriving[id])
				local done = stop.noBooth or M.option("Booths", true) == false
					or (stop.booth and (not M.busDue(stop) or findBus(id)))
				if done then hurried[id], hurriedCount, arriving[id] = nil, hurriedCount - 1, nil end
			end
		end
	end)
	-- An error once, and the stops are let go (the minute update carries on).
	if not ok then
		print("[MapToMapBus] arrival hurry: " .. tostring(err))
		hurried, hurriedCount, arriving = {}, 0, {}
	end
end)
