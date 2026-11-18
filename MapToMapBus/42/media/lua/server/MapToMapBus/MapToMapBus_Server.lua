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

-- Riders on a server -----------------------------------------------------------
-- On a server the rider's own client can't move them or make them safe (the
-- server owns both, and anti-cheat flags a client that jumps). So the client
-- asks, and the server does it the way its own admin commands do (through the
-- Java side: GameServer.sendTeleport, setGodMod/setGhostMode plus
-- sendPlayerExtraInfo). Only riders with an open ticket, only to their ticket's
-- stop. While a rider is protected the server also calms the zombies round them
-- (it owns the zombies too).

local protected = {}   -- player -> { calmed = { zombie -> wasUseless } }
local MOVE_REACH = 60  -- tiles from the ticket's stop a move may land (landing search, kerb)

local function calmRadius()
	return math.max(0, tonumber(M.option("GraceCalmRadius", 18)) or 18)
end

local function calmAround(player, state)
	local list = getCell():getZombieList()
	local px, py, r = player:getX(), player:getY(), calmRadius()
	for i = 0, list:size() - 1 do
		local zed = list:get(i)
		if zed and not zed:isDead() and math.abs(zed:getX() - px) < r and math.abs(zed:getY() - py) < r then
			pcall(function() zed:setTarget(nil) end)
			if state.calmed[zed] == nil then
				local was = false
				pcall(function() was = zed:isUseless() end)
				state.calmed[zed] = was
				pcall(function() zed:setUseless(true) end)
			end
		end
	end
end

local function setSafe(player, on)
	local done = MapToMapBusJava and MapToMapBusJava.serverProtect and MapToMapBusJava.serverProtect(player, on)
	if not done then
		pcall(function() player:setGhostMode(on) end)
		pcall(function() player:setGodMod(on) end)
	end
	-- Remembered on the player, so one who drops mid-ride is made normal again
	-- when they are next seen (a reconnect, a restart).
	pcall(function() player:getModData().MapToMapBusSafe = on or nil end)
end

local function protectRider(player, on)
	if on then
		if not protected[player] then
			protected[player] = { calmed = {} }
			setSafe(player, true)
		end
		return
	end
	local state = protected[player]
	protected[player] = nil
	if state then
		for zed, was in pairs(state.calmed) do pcall(function() zed:setUseless(was) end) end
	end
	setSafe(player, false)
end
M.protectRider = protectRider

local calmTick = 0
Events.OnTick.Add(function()
	if not isServer() then return end
	calmTick = calmTick + 1
	if calmTick % 10 ~= 0 then return end
	for player, state in pairs(protected) do
		local ok = pcall(calmAround, player, state)
		if not ok then protected[player] = nil end
	end
end)

-- A rider who dropped mid-ride (their ride never ended) is let go the next
-- time the server sees them, so nobody keeps god mode from a bus.
Events.EveryOneMinute.Add(function()
	if not isServer() then return end
	local players = getOnlinePlayers()
	for i = 0, players:size() - 1 do
		local p = players:get(i)
		local ok, safe = pcall(function() return p:getModData().MapToMapBusSafe end)
		if ok and safe and not protected[p] then
			print("[MapToMapBus] " .. who(p) .. " was still safe from a ride that never ended: back to normal")
			pcall(setSafe, p, false)
		end
	end
end)

local function onRiderCommand(command, player, args)
	if command == "protect" then
		if args.on then
			if not openTicket(player, args) then return end
			protectRider(player, true)
		else
			protectRider(player, false)
		end
	elseif command == "move" then
		local t = openTicket(player, args)
		local stop = t and M.stops[t.to]
		local x, y, z = tonumber(args.x), tonumber(args.y), tonumber(args.z) or 0
		if not (stop and x and y) or math.abs(x - stop.x) > MOVE_REACH or math.abs(y - stop.y) > MOVE_REACH then
			print("[MapToMapBus] ticket office: refused to move " .. who(player) .. " to " .. tostring(x) .. "," .. tostring(y)
				.. " (not their ticket's stop)")
			return
		end
		local done = MapToMapBusJava and MapToMapBusJava.serverTeleport and MapToMapBusJava.serverTeleport(player, x, y, z)
		-- Without the Java side on the server, the client moves itself (as before).
		if not done then reply(player, "moveSelf", { x = x, y = y, z = z, playerNum = args.playerNum }) end
	end
end

local function onClientCommand(module, command, player, args)
	if module ~= M.MOD_ID or not args then return end
	if command == "protect" or command == "move" then return onRiderCommand(command, player, args) end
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
	tickets[riderKey(player, args)] = { id = nextTicket, item = item, count = count, at = nowMs(), to = to.id }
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
