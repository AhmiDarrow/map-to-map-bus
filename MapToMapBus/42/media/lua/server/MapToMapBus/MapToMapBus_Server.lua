-- Map to Map Bus: the ticket office. Checks the timetable and takes the fare,
-- then tells the rider's client to go. In single player sendClientCommand does
-- reach OnClientCommand, but sendServerCommand does nothing (it only runs on a
-- server), so replies go through reply() below.
require "MapToMapBus/MapToMapBus_Core"

local M = MapToMapBus

local function removeOne(inv, itemType)
	local item = inv:getFirstTypeRecurse(itemType)
	if not item then return false end
	local container = item:getContainer()
	container:DoRemoveItem(item)
	if isServer() then sendRemoveItemFromContainer(container, item) end
	return true
end

-- Take the fare: loose bills first; short of those, the office opens a $100
-- bundle and the change goes into the rider's inventory as bills.
local function takeFare(player, lineId, from, to)
	local itemType, count = M.fare(lineId, from, to)
	if count <= 0 then return true end
	if not M.countFare(player, lineId, from, to) then return false end
	local inv = player:getInventory()
	for _ = 1, count do
		if not removeOne(inv, itemType) then
			if itemType ~= "Base.Money" or not removeOne(inv, M.BUNDLE) then return false end
			for _ = 1, M.BUNDLE_COUNT do
				local bill = inv:AddItem(itemType)
				if bill and isServer() then pcall(sendAddItemToContainer, inv, bill) end
			end
			if not removeOne(inv, itemType) then return false end
		end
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

local function who(player)
	local ok, name = pcall(function() return player:getUsername() end)
	return ok and name or "a player"
end

local function deny(player, reason, args)
	print("[MapToMapBus] ticket office: " .. who(player) .. " refused " .. tostring(args and args.line) .. " "
		.. tostring(args and args.from) .. " -> " .. tostring(args and args.to) .. ": " .. tostring(reason))
	reply(player, "denied", { reason = reason, playerNum = args and args.playerNum })
end

-- Tickets: one open ticket per rider. It is closed when the ride ends ("done")
-- or refunded once ("refund"); a ticket left open by a crash lapses after an
-- hour of real time.
local tickets, nextTicket = {}, 0
local TICKET_MS = 60 * 60 * 1000

local function riderKey(player, args)
	local ok, name = pcall(function() return player:getUsername() end)
	local num = args and args.playerNum
	if num == nil then pcall(function() num = player:getPlayerNum() end) end
	return tostring(ok and name or "") .. ":" .. tostring(num or 0)
end

local function nowMs()
	local ok, ms = pcall(getTimestampMs)
	return ok and ms or 0
end

local function openTicket(player, args)
	local t = tickets[riderKey(player, args)]
	if t and nowMs() - t.at < TICKET_MS then return t end
	return nil
end

local function giveBack(player, t)
	if t.count <= 0 then return end
	local inv = player:getInventory()
	for _ = 1, t.count do
		local item = inv:AddItem(t.item)
		if item and isServer() then pcall(sendAddItemToContainer, inv, item) end
	end
end

local function onTicket(command, player, args)
	local key = riderKey(player, args)
	local t = tickets[key]
	if not t or t.id ~= args.ticket then return end
	tickets[key] = nil
	if command == "refund" then
		giveBack(player, t)
		print("[MapToMapBus] ticket office: ticket " .. t.id .. " refunded to " .. who(player) .. " (" .. t.count .. " x " .. t.item .. ")")
	else
		print("[MapToMapBus] ticket office: ticket " .. t.id .. " used, " .. who(player) .. " got there")
	end
end

local function onClientCommand(module, command, player, args)
	if module ~= M.MOD_ID or not args then return end
	if command == "refund" or command == "done" then return onTicket(command, player, args) end
	-- A rider is landing at a stop: get its booth and bus in now.
	if command == "arriving" then
		if M.hurryStop and args.stop then M.hurryStop(args.stop) end
		return
	end
	if command ~= "ride" then return end
	M.ensureAutoStops()
	local from, to = M.stops[args.from], M.stops[args.to]
	local ok, reason = M.canRide(from, to, args.line)
	if not ok then return deny(player, reason, args) end
	if player:getVehicle() then return deny(player, "IGUI_MapToMapBus_InVehicle", args) end
	-- The rider has to be standing at the stop they are leaving from.
	local r = (tonumber(M.option("StopRadius", 12)) or 12) + 2
	local dx, dy = player:getX() - from.x, player:getY() - from.y
	if dx * dx + dy * dy > r * r then return deny(player, "IGUI_MapToMapBus_TooFar", args) end
	if openTicket(player, args) then return deny(player, "IGUI_MapToMapBus_AlreadyRiding", args) end
	if not takeFare(player, args.line, from, to) then return deny(player, "IGUI_MapToMapBus_NoFare", args) end
	nextTicket = nextTicket + 1
	local item, count = M.fare(args.line, from, to)
	tickets[riderKey(player, args)] = { id = nextTicket, item = item, count = count, at = nowMs() }
	print("[MapToMapBus] ticket office: ticket " .. nextTicket .. " to " .. who(player) .. ", " .. args.line .. " "
		.. from.id .. " -> " .. to.id .. ", fare " .. count .. " x " .. item)
	reply(player, "depart", { from = from.id, to = to.id, line = args.line, playerNum = args.playerNum, ticket = nextTicket })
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
			local n, maps = 0, M.loadedMaps()
			for _, id in ipairs(M.stopOrder) do
				local s = M.stops[id]
				if M.hasLine(s, lineId) and M.reach(s, maps) then n = n + 1 end
			end
			local args = { line = lineId, ["until"] = arrive + wait, stops = n }
			if isServer() then
				sendServerCommand(M.MOD_ID, "news", args)
			else
				triggerEvent("OnServerCommand", M.MOD_ID, "news", args)
			end
		end
	end
end
local newsError
Events.EveryOneMinute.Add(function()
	local ok, err = pcall(news)
	-- An error once, not every minute.
	if not ok and tostring(err) ~= newsError then
		newsError = tostring(err)
		print("[MapToMapBus] bus news: " .. newsError)
	end
end)
