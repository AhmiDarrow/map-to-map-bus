-- Map to Map Bus: the ticket office. Checks the timetable and takes the fare,
-- then tells the rider's client to go. In single player sendClientCommand does
-- reach OnClientCommand, but sendServerCommand does nothing (it only runs on a
-- server), so replies go through reply() below.
require "MapToMapBus/MapToMapBus_Core"

local M = MapToMapBus

local function takeFare(player, lineId)
	local itemType, count = M.fare(lineId)
	if count <= 0 then return true end
	local ok = M.countFare(player, lineId)
	if not ok then return false end
	local inv = player:getInventory()
	for _ = 1, count do
		local item = inv:getFirstTypeRecurse(itemType)
		if not item then return false end
		local container = item:getContainer()
		container:DoRemoveItem(item)
		if isServer() then sendRemoveItemFromContainer(container, item) end
	end
	return true
end

-- To the rider's client: over the network on a server, straight to the
-- client's OnServerCommand handlers in single player.
local function reply(player, command, args)
	if isServer() then
		sendServerCommand(player, M.MOD_ID, command, args)
	else
		triggerEvent("OnServerCommand", M.MOD_ID, command, args)
	end
end
M.reply = reply

local function deny(player, reason, args)
	reply(player, "denied", { reason = reason, playerNum = args and args.playerNum })
end

local function onClientCommand(module, command, player, args)
	if module ~= M.MOD_ID or command ~= "ride" or not args then return end
	M.ensureAutoStops()
	local from, to = M.stops[args.from], M.stops[args.to]
	local ok, reason = M.canRide(from, to, args.line)
	if not ok then return deny(player, reason, args) end
	if player:getVehicle() then return deny(player, "IGUI_MapToMapBus_InVehicle", args) end
	-- The rider has to be standing at the stop they are leaving from.
	local r = (tonumber(M.option("StopRadius", 12)) or 12) + 2
	local dx, dy = player:getX() - from.x, player:getY() - from.y
	if dx * dx + dy * dy > r * r then return deny(player, "IGUI_MapToMapBus_TooFar", args) end
	if not takeFare(player, args.line) then return deny(player, "IGUI_MapToMapBus_NoFare", args) end
	reply(player, "depart", { from = from.id, to = to.id, line = args.line, playerNum = args.playerNum })
end

Events.OnClientCommand.Add(onClientCommand)

-- Bus news: when a line's bus pulls in, every player hears of it, once per
-- visit (remembered in the save, so a reload doesn't say it again).
local function news()
	if not M.enabled() or M.option("BusNews", true) == false then return end
	M.ensureAutoStops()
	local _, arrive, wait = M.schedule()
	local windowDay = M.dayIndex() - (M.hour() < arrive and 1 or 0)
	local said = ModData.getOrCreate("MapToMapBus")
	said.news = said.news or {}
	for _, lineId in ipairs(M.lineOrder) do
		if M.lineEnabled(lineId) and M.isBoarding(lineId) and said.news[lineId] ~= windowDay then
			said.news[lineId] = windowDay
			local n = 0
			for _, id in ipairs(M.stopOrder) do if M.hasLine(M.stops[id], lineId) then n = n + 1 end end
			local args = { line = lineId, ["until"] = arrive + wait, stops = n }
			if isServer() then
				sendServerCommand(M.MOD_ID, "news", args)
			else
				triggerEvent("OnServerCommand", M.MOD_ID, "news", args)
			end
		end
	end
end
Events.EveryOneMinute.Add(function() pcall(news) end)
