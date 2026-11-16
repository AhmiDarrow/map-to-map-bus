-- Map to Map Bus: the ticket office. Checks the timetable and takes the fare,
-- then tells the rider's client to go. In single player sendClientCommand and
-- sendServerCommand loop back through these same events.
require "MapToMapBus/MapToMapBus_Core"

local M = MapToMapBus

local function takeFare(player)
	local itemType, count = M.fare()
	if count <= 0 then return true end
	local ok = M.countFare(player)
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

local function deny(player, reason)
	sendServerCommand(player, M.MOD_ID, "denied", { reason = reason })
end

local function onClientCommand(module, command, player, args)
	if module ~= M.MOD_ID or command ~= "ride" or not args then return end
	M.ensureAutoStops()
	local from, to = M.stops[args.from], M.stops[args.to]
	local ok, reason = M.canRide(from, to, args.line)
	if not ok then return deny(player, reason) end
	if player:getVehicle() then return deny(player, "IGUI_MapToMapBus_InVehicle") end
	-- The rider has to be standing at the stop they are leaving from.
	local r = (tonumber(M.option("StopRadius", 12)) or 12) + 2
	local dx, dy = player:getX() - from.x, player:getY() - from.y
	if dx * dx + dy * dy > r * r then return deny(player, "IGUI_MapToMapBus_TooFar") end
	if not takeFare(player) then return deny(player, "IGUI_MapToMapBus_NoFare") end
	sendServerCommand(player, M.MOD_ID, "depart", { from = from.id, to = to.id, line = args.line })
end

Events.OnClientCommand.Add(onClientCommand)
