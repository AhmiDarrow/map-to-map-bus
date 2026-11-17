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
