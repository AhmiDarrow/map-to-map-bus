-- Map to Map Bus: bus stop menu, the ride itself, and arrival.
require "MapToMapBus/MapToMapBus_Core"
require "MapToMapBus/MapToMapBus_Booths"
require "ISUI/ISUIElement"

local M = MapToMapBus

-- Ride overlay -------------------------------------------------------------

local Ride = ISUIElement:derive("MapToMapBusRide")

function Ride:new(text)
	local o = ISUIElement.new(self, 0, 0, getCore():getScreenWidth(), getCore():getScreenHeight())
	o.text = text
	o.alpha = 0
	o.target = 1
	o:setAlwaysOnTop(true)
	o:setCapture(true)
	return o
end

function Ride:render()
	local step = UIManager.getMillisSinceLastRender() / 600
	if self.alpha < self.target then self.alpha = math.min(self.target, self.alpha + step)
	elseif self.alpha > self.target then self.alpha = math.max(self.target, self.alpha - step) end
	self:drawRect(0, 0, self.width, self.height, self.alpha, 0, 0, 0)
	local font = UIFont.Large
	local tw = getTextManager():MeasureStringX(font, self.text)
	self:drawText(self.text, (self.width - tw) / 2, self.height / 2 - 20, 1, 1, 1, self.alpha, font)
	if self.target == 0 and self.alpha <= 0 then self:removeFromUIManager() end
end

-- Travel -------------------------------------------------------------------

local trip -- the ride in progress, see depart()
local onTick

-- Hours of sitting on a bus, applied to the rider on arrival.
local PER_HOUR = { HUNGER = 0.015, THIRST = 0.025, FATIGUE = 0.02, BOREDOM = 1.5 }

local function rideCost(player, hours)
	if hours <= 0 or not CharacterStat then return end
	local stats = player:getStats()
	for key, rate in pairs(PER_HOUR) do
		local stat = CharacterStat[key]
		if stat then
			pcall(function()
				local v = stats:get(stat) + rate * hours
				stats:set(stat, math.min(v, stat:getMaximumValue()))
			end)
		end
	end
end

-- Nearest square around (x,y,z) a person can stand on: floor, no water, free,
-- outdoors first. nil until the cell has streamed in.
local function landing(x, y, z)
	local cell = getCell()
	if not cell:getGridSquare(x, y, z) then return nil end
	local indoors
	for r = 0, 30 do
		for dx = -r, r do
			for dy = -r, r do
				if math.max(math.abs(dx), math.abs(dy)) == r then
					local sq = cell:getGridSquare(x + dx, y + dy, z)
					if sq and sq:getFloor() and sq:isFree(false) and not sq:getFloor():hasProperty(IsoFlagType.water) then
						if sq:isOutside() then return sq end
						indoors = indoors or sq
					end
				end
			end
		end
	end
	return indoors or cell:getGridSquare(x, y, z)
end

-- The ride ---------------------------------------------------------------------
-- With the Java side (ZombieBuddy) every ride is covered by the ride screen and
-- lasts at least the sandbox minimum. A ride to a map that isn't loaded mounts
-- it into the running world first: no save, no reload, nothing else loaded.
-- The game keeps running behind the screen, so the rider is a ghost (zombies
-- ignore them) and can't be hurt until they step off. On arrival the clock
-- moves forward by the trip's hours (real distance at the bus speed) and the
-- rider pays the hunger, thirst and tiredness of those hours.
-- Without the Java side only rides within the loaded maps run, behind the
-- simple fade overlay.

local function protect(p, on)
	if on then
		local ok, v = pcall(function() return p:isGhostMode() end)
		trip.wasGhost = ok and v or false
		ok, v = pcall(function() return p:isGodMod() end)
		trip.wasGod = ok and v or false
	end
	pcall(function() p:setGhostMode(on or trip.wasGhost) end)
	pcall(function() p:setGodMod(on or trip.wasGod) end)
end

local function refund(p)
	local itemType, count = M.fare()
	if count > 0 then pcall(function() p:getInventory():AddItems(itemType, count) end) end
end

local function stopTrip(p)
	protect(p, false)
	trip = nil
	Events.OnTick.Remove(onTick)
end

-- The ride is over. While the Java screen is still up (it stays for the ride's
-- minimum length, or fades at once after a failure), the rider stays a ghost:
-- the "landed" phase waits for the screen to go.
local function finish(p, ok, reason)
	if trip.overlay then trip.overlay.target = 0 end
	if trip.java then MapToMapBusJava.arrived(not ok) end
	if not ok then
		refund(p)
		HaloTextHelper.addBadText(p, getText(reason or "IGUI_MapToMapBus_AddFailed"))
	end
	if trip.java and MapToMapBusJava.screenUp() then
		trip.phase, trip.t = "landed", 0
	else
		stopTrip(p)
	end
end

local function tick()
	local p = trip.player
	trip.t = trip.t + 1
	if trip.phase == "landed" then
		if not MapToMapBusJava.screenUp() or trip.t > 60 * 60 * 6 then stopTrip(p) end
	elseif trip.phase == "board" then
		-- The Java screen fades itself in over 0.6 s; the Lua overlay reports its own alpha.
		local covered = (trip.overlay and trip.overlay.alpha >= 1) or (not trip.overlay and trip.t >= 40)
		if covered then trip.phase, trip.t = trip.mount and "mounting" or "teleport", 0 end
	elseif trip.phase == "mounting" then
		local state = MapToMapBusJava.mountState()
		if state == "parsed" then
			local err = MapToMapBusJava.mountCommit()
			if err ~= "" then return finish(p, false, err) end
			trip.phase, trip.t = "teleport", 0
		elseif string.sub(state, 1, 5) == "error" or trip.t > 60 * 60 * 5 then
			print("[MapToMapBus] mount failed: " .. tostring(state))
			return finish(p, false, "IGUI_MapToMapBus_AddFailed")
		end
	elseif trip.phase == "teleport" then
		p:teleportTo(trip.stop.x + 0.5, trip.stop.y + 0.5, trip.stop.z)
		trip.phase, trip.t = "arrive", 0
	elseif trip.phase == "arrive" then
		local sq = landing(trip.stop.x, trip.stop.y, trip.stop.z)
		if sq or trip.t > 600 then
			if sq then p:teleportTo(sq:getX() + 0.5, sq:getY() + 0.5, sq:getZ()) end
			rideCost(p, trip.hours)
			if trip.java then MapToMapBusJava.advanceClock(trip.hours) end
			HaloTextHelper.addGoodText(p, getText("IGUI_MapToMapBus_Arrived", trip.stop.name))
			finish(p, true)
		end
	end
end

-- A ride must always end: an error mid-ride refunds the fare and lets the rider go.
onTick = function()
	if not trip then return end
	local ok, err = pcall(tick)
	if not ok and trip then
		print("[MapToMapBus] ride stopped by an error: " .. tostring(err))
		local p = trip.player
		pcall(finish, p, false, "IGUI_MapToMapBus_AddFailed")
		if trip and trip.phase ~= "landed" then stopTrip(p) end
	end
end

local function mapTitle(dir, fallback)
	local ok, info = pcall(getMapInfo, dir)
	return ok and info and info.title or fallback
end

local function depart(player, stop, line, from)
	if trip then
		-- Already riding: this second ticket was paid for, so give it back.
		return refund(player)
	end
	local java = MapToMapBusJava ~= nil
	local loaded = M.stopLoaded(stop)
	if not loaded and not java then
		refund(player)
		return HaloTextHelper.addBadText(player, getText("IGUI_MapToMapBus_NeedJava"))
	end
	trip = { player = player, stop = stop, line = line, phase = "board", t = 0, java = java, mount = not loaded,
		hours = M.tripHours(from, stop) }
	protect(player, true)
	if java then
		-- The ride screen gets its words now, in the player's language.
		local fromName = from and mapTitle(from.map, from.name) or ""
		MapToMapBusJava.rideBegin(line.id, line.name, line.motto or "", fromName, mapTitle(stop.map, stop.name),
			stop.name, getGameTime():getTimeOfDay(), trip.hours, tonumber(M.option("MinRideSeconds", 30)) or 30)
		if trip.mount then
			local dirs = table.concat(M.worldDirs(stop.map), ";")
			MapToMapBusJava.prefetch(dirs)
			local err = MapToMapBusJava.mountStart(dirs)
			if err ~= "" then return finish(player, false, err) end
		end
	else
		local overlay = Ride:new(getText("IGUI_MapToMapBus_Riding", line.name, stop.name))
		overlay:initialise()
		overlay:addToUIManager()
		trip.overlay = overlay
	end
	Events.OnTick.Add(onTick)
end

local function onServerCommand(module, command, args)
	if module ~= M.MOD_ID then return end
	-- Split-screen: the reply names which local player bought the ticket.
	local player = args and args.playerNum and getSpecificPlayer(args.playerNum) or getPlayer()
	if not player then return end
	if command == "depart" then
		local stop, line = M.stops[args.to], M.lines[args.line]
		if stop and line then depart(player, stop, line, M.stops[args.from]) end
	elseif command == "denied" then
		HaloTextHelper.addBadText(player, getText(args.reason or "IGUI_MapToMapBus_NoRoute"))
	end
end
Events.OnServerCommand.Add(onServerCommand)

-- Bus stop menu ------------------------------------------------------------

local function hourText(h)
	return string.format("%02d:00", h % 24)
end

local function onRide(player, from, to, lineId)
	if trip then return end
	sendClientCommand(player, M.MOD_ID, "ride", { from = from.id, to = to.id, line = lineId, playerNum = player:getPlayerNum() })
end

local function fareText()
	local itemType, count = M.fare()
	if count <= 0 then return getText("IGUI_MapToMapBus_Free") end
	local name = itemType
	local script = getScriptManager():FindItem(itemType)
	if script then name = script:getDisplayName() end
	return count .. " x " .. name
end

-- `stop` is the booth or bus the player right-clicked. A stop with no booth
-- (no open ground near it) is still served anywhere within its radius.
local function fillMenu(playerNum, context, stop)
	if not M.enabled() or trip then return end
	local player = getSpecificPlayer(playerNum)
	if not player or player:getVehicle() then return end
	if not stop then
		stop = M.stopNear(player:getX(), player:getY())
		if stop and stop.booth then stop = nil end
	end
	if not stop then return end

	local root = context:addOption(getText("IGUI_MapToMapBus_Stop", stop.name))
	local sub = ISContextMenu:getNew(context)
	context:addSubMenu(root, sub)
	local paid = M.countFare(player)
	local fare = fareText()
	local any = false

	for _, lineId in ipairs(stop.lines) do
		local line = M.lines[lineId]
		if line and M.lineEnabled(lineId) then
			any = true
			local dests = M.destinations(stop, lineId)
			if #dests == 0 then
				local o = sub:addOption(getText("IGUI_MapToMapBus_NoDest", line.name))
				o.notAvailable = true
			elseif M.isBoarding(lineId) then
				local maps = M.loadedMaps()
				for _, dest in ipairs(dests) do
					local o = sub:addOption(getText("IGUI_MapToMapBus_Ride", line.name, dest.name), player, onRide, stop, dest, lineId)
					local tip = ISWorldObjectContextMenu.addToolTip()
					tip.description = line.motto .. " <LINE> " .. getText("IGUI_MapToMapBus_Fare", fare)
					local blocked
					if not M.stopLoaded(dest, maps) then
						-- Another world: say so, and ask the Java side before the fare is taken.
						tip.description = tip.description .. " <LINE> " .. getText("IGUI_MapToMapBus_OtherWorld")
						blocked = MapToMapBusJava and MapToMapBusJava.check(table.concat(M.worldDirs(dest.map), ";")) or "IGUI_MapToMapBus_NeedJava"
						if blocked == "" then blocked = nil end
					end
					if not paid then blocked = blocked or "IGUI_MapToMapBus_NoFare" end
					if blocked then
						o.notAvailable = true
						tip.description = tip.description .. " <LINE> <RGB:1,0.3,0.3> " .. getText(blocked)
					end
					o.toolTip = tip
				end
			else
				local day = M.nextServiceDay(lineId)
				local text
				if day then
					local inDays = day - M.dayIndex()
					text = getText("IGUI_MapToMapBus_Next", line.name, inDays == 0 and getText("IGUI_MapToMapBus_Today")
						or inDays == 1 and getText("IGUI_MapToMapBus_Tomorrow")
						or getText("IGUI_MapToMapBus_InDays", inDays), hourText(tonumber(M.option("ArrivalHour", 9)) or 9))
				else
					text = getText("IGUI_MapToMapBus_NoService", line.name)
				end
				local o = sub:addOption(text)
				o.notAvailable = true
			end
		end
	end
	if not any then context:removeOptionByName(root.name) end
end

Events.OnFillWorldObjectContextMenu.Add(function(playerNum, context, worldobjects, test)
	if test then return end
	local stop
	for _, obj in ipairs(worldobjects) do
		stop = M.objectStop(obj)
		if stop then break end
		-- The clicked square's other objects count too: a click on the kerb
		-- in front of the booth, or on a bus window, lands on that square.
		local sq = obj.getSquare and obj:getSquare()
		if sq then
			local objs = sq:getObjects()
			for i = 0, objs:size() - 1 do
				stop = M.objectStop(objs:get(i))
				if stop then break end
			end
		end
		if stop then break end
	end
	fillMenu(playerNum, context, stop)
end)

-- Booths and buses can't be knocked down: the sledgehammer and dismantle
-- cursors pass them over. (No IsMoveAble or CanScrap on their tiles, so they
-- can't be picked up or scrapped either.)
local function guard()
	if ISDestroyCursor and not ISDestroyCursor.mapToMapBusGuard then
		local canDestroy = ISDestroyCursor.canDestroy
		ISDestroyCursor.canDestroy = function(self, object)
			if M.objectStop(object) or (object and object.getSprite and object:getSprite()
					and (object:getSprite():getName() or ""):sub(1, #M.TILE_PREFIX) == M.TILE_PREFIX) then
				return false
			end
			return canDestroy(self, object)
		end
		ISDestroyCursor.mapToMapBusGuard = true
	end
end
Events.OnGameStart.Add(guard)

-- "The bus is here" -------------------------------------------------------

local announced = {}

Events.EveryOneMinute.Add(function()
	if not M.enabled() then return end
	local player = getPlayer()
	if not player or trip then return end
	local stop = M.stopNear(player:getX(), player:getY())
	if not stop then return end
	for _, lineId in ipairs(stop.lines) do
		-- One announcement per boarding window, even when it runs past midnight.
		local _, arrive = M.schedule()
		local windowDay = M.dayIndex() - (M.hour() < arrive and 1 or 0)
		local key = stop.id .. ":" .. lineId .. ":" .. windowDay
		if M.isBoarding(lineId) and #M.destinations(stop, lineId) > 0 and not announced[key] then
			announced[key] = true
			HaloTextHelper.addGoodText(player, getText("IGUI_MapToMapBus_Here", M.lines[lineId].name))
		end
	end
end)
