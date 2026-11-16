-- Map to Map Bus: bus stop menu, the ride itself, and arrival.
require "MapToMapBus/MapToMapBus_Core"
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

local trip -- { player, stop, line, phase, t, overlay }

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

local function onTick()
	if not trip then return end
	local p = trip.player
	trip.t = trip.t + 1
	if trip.phase == "board" and trip.overlay.alpha >= 1 then
		p:teleportTo(trip.stop.x + 0.5, trip.stop.y + 0.5, trip.stop.z)
		trip.phase, trip.t = "arrive", 0
	elseif trip.phase == "arrive" then
		local sq = landing(trip.stop.x, trip.stop.y, trip.stop.z)
		if sq or trip.t > 600 then
			if sq then p:teleportTo(sq:getX() + 0.5, sq:getY() + 0.5, sq:getZ()) end
			rideCost(p, tonumber(M.option("TravelHours", 6)) or 0)
			trip.overlay.target = 0
			HaloTextHelper.addText(p, getText("IGUI_MapToMapBus_Arrived", trip.stop.name), HaloTextHelper.getColorGreen())
			trip = nil
			Events.OnTick.Remove(onTick)
		end
	end
end

local function depart(player, stop, line)
	if trip then return end
	local overlay = Ride:new(getText("IGUI_MapToMapBus_Riding", line.name, stop.name))
	overlay:initialise()
	overlay:addToUIManager()
	trip = { player = player, stop = stop, line = line, phase = "board", t = 0, overlay = overlay }
	Events.OnTick.Add(onTick)
end

local function onServerCommand(module, command, args)
	if module ~= M.MOD_ID then return end
	local player = getPlayer()
	if not player then return end
	if command == "depart" then
		local stop, line = M.stops[args.to], M.lines[args.line]
		if stop and line then depart(player, stop, line) end
	elseif command == "denied" then
		HaloTextHelper.addText(player, getText(args.reason or "IGUI_MapToMapBus_NoRoute"), HaloTextHelper.getColorRed())
	end
end
Events.OnServerCommand.Add(onServerCommand)

-- Bus stop menu ------------------------------------------------------------

local function hourText(h)
	return string.format("%02d:00", h % 24)
end

local function onRide(player, from, to, lineId)
	sendClientCommand(player, M.MOD_ID, "ride", { from = from.id, to = to.id, line = lineId })
end

local function fareText()
	local itemType, count = M.fare()
	if count <= 0 then return getText("IGUI_MapToMapBus_Free") end
	local name = itemType
	local script = getScriptManager():FindItem(itemType)
	if script then name = script:getDisplayName() end
	return count .. " x " .. name
end

local function fillMenu(playerNum, context)
	if not M.enabled() then return end
	local player = getSpecificPlayer(playerNum)
	if not player or player:getVehicle() then return end
	local stop = M.stopNear(player:getX(), player:getY())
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
				for _, dest in ipairs(dests) do
					local o = sub:addOption(getText("IGUI_MapToMapBus_Ride", line.name, dest.name), player, onRide, stop, dest, lineId)
					local tip = ISWorldObjectContextMenu.addToolTip()
					tip.description = line.motto .. " <LINE> " .. getText("IGUI_MapToMapBus_Fare", fare)
					if not paid then
						o.notAvailable = true
						tip.description = tip.description .. " <LINE> <RGB:1,0.3,0.3> " .. getText("IGUI_MapToMapBus_NoFare")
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
	fillMenu(playerNum, context)
end)

-- "The bus is here" -------------------------------------------------------

local announced = {}

Events.EveryOneMinute.Add(function()
	if not M.enabled() then return end
	local player = getPlayer()
	if not player or trip then return end
	local stop = M.stopNear(player:getX(), player:getY())
	if not stop then return end
	for _, lineId in ipairs(stop.lines) do
		local key = stop.id .. ":" .. lineId .. ":" .. M.dayIndex()
		if M.isBoarding(lineId) and #M.destinations(stop, lineId) > 0 and not announced[key] then
			announced[key] = true
			HaloTextHelper.addText(player, getText("IGUI_MapToMapBus_Here", M.lines[lineId].name), HaloTextHelper.getColorGreen())
		end
	end
end)
