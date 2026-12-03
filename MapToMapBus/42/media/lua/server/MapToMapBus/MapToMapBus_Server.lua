-- Map to Map Bus: the ticket office. Checks the timetable and takes the fare,
-- then tells the rider's client to go. In single player sendClientCommand does
-- reach OnClientCommand, but sendServerCommand does nothing (it only runs on a
-- server), so replies go through reply() below.
-- Server side only: on a multiplayer client this file does nothing (it would
-- otherwise announce bus news a second time).
if isClient() then return end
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
	local function cut(v) return tostring(v):sub(1, 48):gsub("[%c]", "?") end
	print("[MapToMapBus] ticket office: " .. who(player) .. " refused " .. cut(args and args.line) .. " "
		.. cut(args and args.from) .. " -> " .. cut(args and args.to) .. ": " .. cut(reason))
	reply(player, "denied", { reason = reason, playerNum = args and args.playerNum })
end

-- Tickets: one open ticket per rider (an account and its player on the
-- server, never a number the client sends). The server owns a ride from the
-- ticket to the stop: it moves the rider (up to MAX_MOVES times, only near the
-- ticket's stop, at the stop's height), keeps them safe until the ticket is
-- closed ("done"), refunded (only before they arrived), or lapses
-- (TicketMinutes), and settles a ticket left open by a rider who dropped mid-ride.
local tickets, nextTicket = {}, 0
-- Longest ride: a slow map mount, the ride screen, the grace (sandbox TicketMinutes).
local function ticketMs() return math.max(1, tonumber(M.option("TicketMinutes", 30)) or 30) * 60 * 1000 end
local MAX_MOVES = 3                -- arrival, the landing square, the kerb
local MOVE_REACH = 60              -- tiles from the ticket's stop a move may land

local function nowMs()
	local ok, ms = pcall(getTimestampMs)
	return ok and ms or 0
end

-- Short, printable: what a client sent, for the log.
local function short(v)
	return tostring(v):sub(1, 48):gsub("[%c]", "?")
end

local function riderKey(player)
	local ok, name = pcall(function() return player:getUsername() end)
	local id
	if isServer() then
		pcall(function() id = player:getOnlineID() end)
	else
		pcall(function() id = player:getPlayerNum() end)
	end
	return tostring(ok and name or "") .. ":" .. tostring(id or 0)
end

local function usernameOf(player)
	local ok, name = pcall(function() return player:getUsername() end)
	return ok and name and tostring(name) or nil
end

-- A ticket that never arrived is refunded. One the rider was kept safe on for
-- more than half a minute only once every ten minutes: getting off is for a
-- change of mind, not a way to stay safe for free.
local SAFE_GRACE_MS, SAFE_REFUND_EVERY_MS = 30 * 1000, 10 * 60 * 1000
local safeRefunds = {}
local function refundOwed(player, t, now)
	if t.arrived then return false end
	if not t.safeSince or now - t.safeSince < SAFE_GRACE_MS then return true end
	local u = usernameOf(player) or riderKey(player)
	local last = safeRefunds[u]
	if last and now - last < SAFE_REFUND_EVERY_MS then return false end
	safeRefunds[u] = now
	return true
end

local function openTicket(player)
	local t = tickets[riderKey(player)]
	if t and nowMs() - t.at < ticketMs() then return t end
	return nil
end

-- Return the unpaid balance so a failed or partial insertion can be retried.
local function giveBack(player, t)
	local ok, inv = pcall(function() return player:getInventory() end)
	if not ok or not inv then return t.count end
	for remaining = t.count, 1, -1 do
		local added, item = pcall(function() return inv:AddItem(t.item) end)
		if not added or not item then return remaining end
		if isServer() then pcall(sendAddItemToContainer, inv, item) end
	end
	return 0
end

local function refundKey(player)
	return (isServer() and usernameOf(player)) or riderKey(player)
end

local function holdRefund(player, item, count)
	if count <= 0 then return end
	local held = ModData.getOrCreate("MapToMapBusRefunds")
	local key = refundKey(player)
	held[key] = held[key] or {}
	table.insert(held[key], { item = item, count = count })
end

local function payHeldRefund(player, held)
	if not player then return end
	local key = refundKey(player)
	local list = held[key]
	if not list then return end
	local unpaid = {}
	for _, refund in ipairs(list) do
		local remaining = giveBack(player, refund)
		local paid = refund.count - remaining
		if paid > 0 then
			print("[MapToMapBus] ticket office: held refund paid to " .. who(player)
				.. " (" .. paid .. " x " .. refund.item .. ")")
		end
		if remaining > 0 then
			refund.count = remaining
			table.insert(unpaid, refund)
		end
	end
	held[key] = #unpaid > 0 and unpaid or nil
end

-- A command flood from one client is ignored (and said once a minute).
local budget = {}
local function allowed(player)
	local key, now = riderKey(player), nowMs()
	local b = budget[key]
	if not b or now - b.start > 5000 then
		b = { start = now, n = 0 }
		budget[key] = b
	end
	b.n = b.n + 1
	if b.n <= 20 then return true end
	if not b.said or now - b.said > 60000 then
		b.said = now
		print("[MapToMapBus] ticket office: ignoring a flood of commands from " .. who(player))
	end
	return false
end

-- Riders on a server -----------------------------------------------------------
-- On a server the rider's own client can't move them or make them safe (the
-- server owns both, and anti-cheat flags a client that jumps). So the client
-- asks, and the server does it the way its own admin commands do (through the
-- Java side: GameServer.sendTeleport, setGodMod/setGhostMode plus
-- sendPlayerExtraInfo). While a rider is protected and has arrived, the server
-- also calms the zombies round them (it owns the zombies too).

local protected = {}   -- riderKey -> { player, calmed = { zombie -> wasUseless }, n, wasGod, wasGhost }
-- Zombies one rider can hold calmed (sandbox CalmMax).
local function near(x, y, tx, ty, r)
	return math.abs(x - tx) <= r and math.abs(y - ty) <= r
end

-- The longest a rider stays behind the ride screen after arriving: the ride's
-- shortest time, holding at the stop, and a minute's slack.
local function arrivalHoldMs()
	return ((tonumber(M.option("MinRideSeconds", 60)) or 60) + (tonumber(M.option("StopHoldSeconds", 30)) or 30) + 60) * 1000
end

-- Safe before arriving: the shared bus's wait while it stands (t.at is the purchase),
-- then a minute from the bus leaving (t.at is reset then) for the teleport.
local function preArrivalMs(t)
	local ms = 60 * 1000
	if t.departure and not t.departed then ms = ms + math.max(0, tonumber(M.option("BoardingWaitSeconds", 120)) or 120) * 1000 end
	return ms
end

local function graceMs()
	return (tonumber(M.option("ArrivalGraceSeconds", 10)) or 10) * 1000
end

local function calmMax() return math.max(0, tonumber(M.option("CalmMax", 400)) or 400) end

local function calmRadius()
	return math.max(0, tonumber(M.option("GraceCalmRadius", 18)) or 18)
end

local function setSafe(player, on, state)
	-- The rider's body is paused here too, in case the server updates it (see BodyPause.java).
	if MapToMapBusJava and MapToMapBusJava.pauseBody then pcall(MapToMapBusJava.pauseBody, player, on and true or false) end
	local god = on or (state and state.wasGod) or false
	local ghost = on or (state and state.wasGhost) or false
	local done = false
	if MapToMapBusJava and MapToMapBusJava.serverProtect and god == ghost then
		local ok, r = pcall(MapToMapBusJava.serverProtect, player, god)
		done = ok and r
	end
	if not done then
		pcall(function() player:setGhostMode(ghost) end)
		pcall(function() player:setGodMod(god) end)
		if isServer() then pcall(sendPlayerExtraInfo, player) end
	end
	-- Remembered on the player, so one who drops mid-ride is made normal again
	-- when they are next seen (a reconnect, a restart).
	pcall(function() player:getModData().MapToMapBusSafe = on or nil end)
end

local function release(state)
	for zed, was in pairs(state.calmed) do pcall(function() zed:setUseless(was) end) end
	state.calmed, state.n = {}, 0
end

local function protectRider(player, on)
	local key = riderKey(player)
	local state = protected[key]
	if on then
		if not state then
			state = { player = player, calmed = {}, n = 0 }
			pcall(function() state.wasGod = player:isGodMod() end)
			pcall(function() state.wasGhost = player:isGhostMode() end)
			protected[key] = state
			setSafe(player, true)
		end
		return
	end
	protected[key] = nil
	if state then release(state) end
	setSafe(state and state.player or player, false, state)
end
M.protectRider = protectRider

-- Shared departures ------------------------------------------------------------
-- On a server with other players online, a paid rider doesn't leave at once:
-- the bus waits at the stop (sandbox Boarding wait) for others to get on. The
-- riders aboard sit safe behind the ride screen, the bus standing at the stop,
-- and can get off (refunded) until it leaves. Everyone aboard leaves together,
-- each for their own stop. Alone on the server, or in single player, a rider
-- leaves at once.
local departures = {}   -- "stopId|lineId" -> { stop, line, leaveAt, riders = { riderKey -> true } }

local function boardingWait()
	return math.max(0, tonumber(M.option("BoardingWaitSeconds", 120)) or 120)
end

local function othersOnline(player)
	if not isServer() then return false end
	local ok, n = pcall(function()
		local list, c = getOnlinePlayers(), 0
		for i = 0, list:size() - 1 do if list:get(i) ~= player then c = c + 1 end end
		return c
	end)
	return ok and n > 0
end

-- The line whose bus stays at this stop because riders are aboard, or nil.
function M.departingLine(stopId)
	for _, d in pairs(departures) do
		if d.stop == stopId then return d.line end
	end
	return nil
end

-- Every client hears what is boarding where (the stop menu shows it).
local function announceDepartures()
	if not isServer() then return end
	local list, now = {}, nowMs()
	for _, d in pairs(departures) do
		local n = 0
		for _ in pairs(d.riders) do n = n + 1 end
		table.insert(list, { stop = d.stop, line = d.line, aboard = n,
			leaveIn = math.max(0, math.ceil((d.leaveAt - now) / 1000)) })
	end
	pcall(sendServerCommand, M.MOD_ID, "departures", { list = list })
end

local function leaveDeparture(key, t)
	local d = t.departure and departures[t.departure]
	if not d then return end
	d.riders[key] = nil
	local left = false
	for _ in pairs(d.riders) do left = true end
	-- The last rider off: no departure. The bus goes back to its normal day at
	-- the stop (in until its line's window closes), as if nobody had boarded.
	if not left then departures[t.departure] = nil end
	announceDepartures()
end

-- Close a ticket: used (the rider got there) or refunded (only one that never
-- arrived). Either way the rider is let go.
local function closeTicket(player, key, t, refund, why)
	tickets[key] = nil
	if t.departure and not t.departed then leaveDeparture(key, t) end
	if protected[key] then protectRider(protected[key].player or player, false) end
	if refund and not t.arrived and player then
		local remaining = giveBack(player, t)
		holdRefund(player, t.item, remaining)
		print("[MapToMapBus] ticket office: ticket " .. t.id .. " refunded to " .. who(player) .. " ("
			.. (t.count - remaining) .. " x " .. t.item .. ")" .. (remaining > 0 and (", held " .. remaining) or "")
			.. (why and (", " .. why) or ""))
	else
		print("[MapToMapBus] ticket office: ticket " .. t.id .. " closed for " .. who(player)
			.. (t.arrived and ", who got there" or ", no refund") .. (why and (", " .. why) or ""))
	end
end

local function sendOff(dkey, d)
	departures[dkey] = nil
	local here
	if isServer() then
		here = {}
		pcall(function()
			local list = getOnlinePlayers()
			for i = 0, list:size() - 1 do here[list:get(i)] = true end
		end)
	end
	local n = 0
	for rk in pairs(d.riders) do
		local t = tickets[rk]
		if t and t.departure == dkey and not t.departed and here and not here[t.player] then
			t.departure = nil   -- left the game while aboard: refunded when they are next seen
		elseif t and t.departure == dkey and not t.departed then
			t.departed = true
			t.at = nowMs()   -- the ride's own time starts as the bus pulls away
			n = n + 1
			pcall(reply, t.player, "depart", { from = t.from, to = t.to, line = t.line, playerNum = t.playerNum, ticket = t.id })
			if M.hurryStop then M.hurryStop(t.to, true, M.rideHurryMs and M.rideHurryMs()) end   -- its booth and bus in before the rider
		end
	end
	print("[MapToMapBus] ticket office: the " .. d.line .. " leaves " .. d.stop .. " with " .. n .. " aboard")
	announceDepartures()
end

local departTick = 0
Events.OnTick.Add(function()
	departTick = departTick + 1
	if departTick % 30 ~= 0 then return end
	local now, due = nowMs(), nil
	for dkey, d in pairs(departures) do
		if now >= d.leaveAt then due = due or {}; due[dkey] = d end
	end
	if due then for dkey, d in pairs(due) do sendOff(dkey, d) end end
end)

local function onTicket(command, player, args)
	local key = riderKey(player)
	local t = tickets[key]
	if not t or t.id ~= args.ticket then return end
	local now = nowMs()
	local expired = now - t.at >= ticketMs()
	closeTicket(player, key, t, command == "refund" and (expired or refundOwed(player, t, now)))
end

local function clearRadius()
	return math.max(0, tonumber(M.option("ArrivalClearRadius", 8)) or 8)
end

-- Take a zombie out of the world: on a server the way /removezombies does
-- (the clients are told), in single player directly.
local function removeZombie(zed)
	if isServer() and MapToMapBusJava and MapToMapBusJava.serverRemoveZombie
			and MapToMapBusJava.serverRemoveZombie(zed) then
		return
	end
	pcall(function() zed:removeFromWorld() end)
	pcall(function() zed:removeFromSquare() end)
end
M.removeZombie = removeZombie

-- One pass over the zombies for all arrived riders: for the first seconds
-- after arrival the ones right round the rider are cleared away (scattered by
-- the bus), the rest within the calm radius stand idle until the grace is
-- over. Riders whose ticket is closed or lapsed are let go (zombies released).
local calmTick = 0
Events.OnTick.Add(function()
	if not isServer() then return end
	calmTick = calmTick + 1
	if calmTick % 10 ~= 0 then return end
	local riders, now = {}, nowMs()
	for key, state in pairs(protected) do
		local t = tickets[key]
		local ok, x, y = pcall(function() return state.player:getX(), state.player:getY() end)
		local stop = t and M.stops[t.to]
		local why
		-- A rider is safe only while riding: aboard at the stop (the shared bus's
		-- wait, then a minute for the teleport), then behind the screen on arrival.
		local why, refund, tell
		if not t or now - t.at >= ticketMs() then
			why = "ticket closed"
		elseif not t.arrived and ok and t.fromX and not near(x, y, t.fromX, t.fromY, (tonumber(M.option("StopRadius", 12)) or 12) + 4) then
			why, tell = "left the stop before the bus", "IGUI_MapToMapBus_LeftStop"
			refund = refundOwed(state.player, t, now)
		elseif not t.arrived and now - t.at > preArrivalMs(t) then
			why, tell = "safe too long without arriving", "IGUI_MapToMapBus_Forfeit"
		elseif t.arrived and t.arrivedAt and now - t.arrivedAt > arrivalHoldMs() + graceMs() then
			why = "arrived long ago"
		end
		if why and t and why ~= "ticket closed" then
			print("[MapToMapBus] ticket office: " .. who(state.player) .. "'s ticket " .. t.id .. " ended: " .. why)
			pcall(closeTicket, state.player, key, t, refund, why)
			if tell then pcall(reply, state.player, "ended", { ticket = t.id, reason = tell, playerNum = t.playerNum }) end
		end
		if why then
			release(state)
			protected[key] = nil
			pcall(setSafe, state.player, false, state)
		elseif t.arrived and ok then
			-- Clearing round the landing spot only; calming round the stop they came to.
			local atStop = not stop or near(x, y, stop.x, stop.y, MOVE_REACH)
			local clearing = t.clearUntil and now < t.clearUntil and t.landX and near(x, y, t.landX, t.landY, 4)
			if atStop then
				table.insert(riders, { state = state, x = x, y = y, clearing = clearing })
			end
		end
	end
	if #riders == 0 then return end
	local r, cr = calmRadius(), clearRadius()
	if r <= 0 and cr <= 0 then return end
	local ok = pcall(function()
		local list = getCell():getZombieList()
		local doomed = {}
		for i = 0, list:size() - 1 do
			local zed = list:get(i)
			local zx, zy = zed:getX(), zed:getY()
			for _, rider in ipairs(riders) do
				local dx, dy = math.abs(zx - rider.x), math.abs(zy - rider.y)
				if rider.clearing and dx < cr and dy < cr and not zed:isDead() then
					table.insert(doomed, zed)   -- not while walking the list
					break
				elseif dx < r and dy < r and not zed:isDead() then
					local state = rider.state
					pcall(zed.setTarget, zed, nil)
					if state.calmed[zed] == nil and state.n < calmMax() then
						local was = false
						pcall(function() was = zed:isUseless() end)
						state.calmed[zed], state.n = was, state.n + 1
						pcall(zed.setUseless, zed, true)
					end
					break
				end
			end
		end
		for _, zed in ipairs(doomed) do removeZombie(zed) end
	end)
	if not ok then
		for _, rider in ipairs(riders) do release(rider.state) end
	end
end)

-- Every minute: lapsed tickets are settled (refunded if the rider never
-- arrived), and a rider who dropped mid-ride is made normal again when seen.
Events.EveryOneMinute.Add(function()
	local now = nowMs()
	local players, here = nil, nil
	if isServer() then
		players, here = getOnlinePlayers(), {}
		for i = 0, players:size() - 1 do here[players:get(i)] = true end
	end
	for key, t in pairs(tickets) do
		if now - t.at >= ticketMs() then
			if t.arrived or t.count <= 0 or not here then
				-- (single player: the client settles its own ride, and may still be mounting the map)
				closeTicket(t.player, key, t, false, "lapsed")
			elseif here and not here[t.player] then
				-- Gone before arriving: the fare waits for them (paid when next seen).
				holdRefund(t.player, t.item, t.count)
				closeTicket(t.player, key, t, false, "lapsed before arriving; refund held for the rider")
			else
				closeTicket(t.player, key, t, true, "lapsed before arriving")
			end
		end
	end
	local held = ModData and ModData.exists("MapToMapBusRefunds") and ModData.get("MapToMapBusRefunds") or nil
	if held then
		if players then
			for i = 0, players:size() - 1 do payHeldRefund(players:get(i), held) end
		elseif getNumActivePlayers then
			for i = 0, getNumActivePlayers() - 1 do payHeldRefund(getSpecificPlayer(i), held) end
		end
	end
	if not isServer() then return end
	for key, state in pairs(protected) do
		if not here[state.player] then   -- left mid-ride: their zombies go back to normal
			release(state)
			protected[key] = nil
		end
	end
	-- Left while waiting aboard: they got off (refunded when they are next seen).
	for key, t in pairs(tickets) do
		if t.departure and not t.departed and not here[t.player] then
			leaveDeparture(key, t)
			t.departure = nil
		end
	end
	for i = 0, players:size() - 1 do
		local p = players:get(i)
		local ok, safe = pcall(function() return p:getModData().MapToMapBusSafe end)
		if ok and safe and not protected[riderKey(p)] then
			print("[MapToMapBus] " .. who(p) .. " was still safe from a ride that never ended: back to normal")
			pcall(setSafe, p, false)
		end
	end
end)

local function finite(v)
	v = tonumber(v)
	return v and v == v and v > -1e7 and v < 1e7 and v or nil
end

local function onRiderCommand(command, player, args)
	local key = riderKey(player)
	local t = openTicket(player)
	if command == "protect" then
		if args.on then
			local now = nowMs()
			if t and not (t.arrivedAt and now - t.arrivedAt > arrivalHoldMs() + graceMs()) then
				t.safeSince = t.safeSince or now
				protectRider(player, true)
			end
		elseif protected[key] then
			protectRider(player, false)
		end
	elseif command == "landed" then
		-- The ride screen has lifted: 10 more seconds of clearing round the rider.
		if t and t.arrived and not t.landed then
			t.landed = true
			t.clearUntil = nowMs() + (tonumber(M.option("StepOffClearSeconds", 10)) or 10) * 1000
			-- The bus honks that it's in; the dead hear it. The rider's grace is their head start.
			if M.arrivalHorn then pcall(M.arrivalHorn, t.to) end
		end
	elseif command == "move" then
		local stop = t and M.stops[t.to]
		local x, y = finite(args.x), finite(args.y)
		if t and t.departure and not t.departed then
			print("[MapToMapBus] ticket office: refused to move " .. who(player) .. " (their bus has not left)")
			return
		end
		if not (stop and x and y) or t.moves >= MAX_MOVES
				or math.abs(x - stop.x) > MOVE_REACH or math.abs(y - stop.y) > MOVE_REACH then
			print("[MapToMapBus] ticket office: refused to move " .. who(player) .. " to " .. short(args.x) .. ","
				.. short(args.y) .. " (not their ticket's stop, or moved enough)")
			return
		end
		local z = stop.z or 0   -- always the stop's own level
		t.moves, t.arrived = t.moves + 1, true
		t.landX, t.landY = x, y   -- clearing is round where the server put them
		if t.moves == 1 then
			t.arrivedAt = nowMs()
			t.clearUntil = t.arrivedAt + arrivalHoldMs()   -- until they step off (see "landed"), at most this
		end
		local done = MapToMapBusJava and MapToMapBusJava.serverTeleport and MapToMapBusJava.serverTeleport(player, x, y, z)
		-- Without the Java side on the server, the client moves itself (as before).
		if not done then reply(player, "moveSelf", { x = x, y = y, z = z, playerNum = args.playerNum }) end
	end
end

-- Single player: the client teleports the rider itself; the ticket still has to know they arrived.
function M.markArrived(player)
	local t = tickets[riderKey(player)]
	if t then t.arrived = true end
end

local function onClientCommand(module, command, player, args)
	if module ~= M.MOD_ID or type(args) ~= "table" or not player then return end
	if not allowed(player) then return end
	if command == "protect" or command == "move" or command == "landed" then return onRiderCommand(command, player, args) end
	if command == "refund" or command == "done" then return onTicket(command, player, args) end
	-- A rider is landing at their ticket's stop: get its booth and bus in now (once).
	if command == "arriving" then
		local t = openTicket(player)
		if t and not t.hurried and args.stop == t.to and M.hurryStop then
			t.hurried = true
			M.hurryStop(t.to, true)   -- an arrival: its bus bay is cleared of zombies
		end
		return
	end
	if command ~= "ride" then return end
	M.ensureAutoStops()
	local from, to = M.stops[args.from], M.stops[args.to]
	local ok, reason = M.canRide(from, to, args.line)
	-- A bus waiting for passengers can be boarded even if its timetable window closed.
	local dkey = from and (from.id .. "|" .. tostring(args.line))
	if not ok and reason == "IGUI_MapToMapBus_NotHere" and dkey and departures[dkey] then ok = true end
	if not ok then return deny(player, reason, args) end
	if player:getVehicle() then return deny(player, "IGUI_MapToMapBus_InVehicle", args) end
	-- The rider has to be standing at the stop they are leaving from.
	local r = (tonumber(M.option("StopRadius", 12)) or 12) + 2
	local dx, dy = player:getX() - from.x, player:getY() - from.y
	if dx * dx + dy * dy > r * r then return deny(player, "IGUI_MapToMapBus_TooFar", args) end
	local key = riderKey(player)
	local old = tickets[key]
	if old then
		if old.player ~= player then
			closeTicket(player, key, old, true, "the rider left mid-ride")
		elseif nowMs() - old.at >= ticketMs() then
			closeTicket(player, key, old, true, "lapsed before buying another ticket")
		else
			return deny(player, "IGUI_MapToMapBus_AlreadyRiding", args)
		end
	end
	if not takeFare(player, args.line, from, to) then return deny(player, "IGUI_MapToMapBus_NoFare", args) end
	nextTicket = nextTicket + 1
	local item, count = M.fare(args.line, from, to)
	tickets[key] = { id = nextTicket, item = item, count = count, at = nowMs(), to = to.id, player = player, moves = 0,
		fromX = from.x, fromY = from.y }
	print("[MapToMapBus] ticket office: ticket " .. nextTicket .. " to " .. who(player) .. ", " .. args.line .. " "
		.. from.id .. " -> " .. to.id .. ", fare " .. count .. " x " .. item)
	local d, wait = departures[dkey], boardingWait()
	if d or (wait > 0 and othersOnline(player)) then
		if not d then
			d = { stop = from.id, line = args.line, leaveAt = nowMs() + wait * 1000, riders = {} }
			departures[dkey] = d
			print("[MapToMapBus] ticket office: the " .. args.line .. " at " .. from.id .. " waits " .. wait .. " s for passengers")
		end
		d.riders[key] = true
		local t = tickets[key]
		t.departure, t.from, t.line, t.playerNum = dkey, from.id, args.line, args.playerNum
		reply(player, "boarding", { from = from.id, to = to.id, line = args.line, playerNum = args.playerNum, ticket = nextTicket,
			leaveIn = math.max(1, math.ceil((d.leaveAt - nowMs()) / 1000)) })
		announceDepartures()
		return
	end
	reply(player, "depart", { from = from.id, to = to.id, line = args.line, playerNum = args.playerNum, ticket = nextTicket })
	-- The destination's booth and bus go in while the ride screen is up, as its ground loads.
	if M.hurryStop then M.hurryStop(to.id, true, M.rideHurryMs and M.rideHurryMs()) end
end

Events.OnClientCommand.Add(onClientCommand)

-- Only loaded origins can board; an addable map can still be a destination.
local function newsStopCount(lineId, maps)
	local origins, destinations = {}, {}
	for _, id in ipairs(M.stopOrder) do
		local stop = M.stops[id]
		if M.hasLine(stop, lineId) then
			local reach = M.reach(stop, maps)
			if reach then table.insert(destinations, stop) end
			if reach == "loaded" then table.insert(origins, stop) end
		end
	end
	local count = 0
	for _, from in ipairs(origins) do
		for _, to in ipairs(destinations) do
			if M.routes(from, to, lineId) then
				count = count + 1
				break
			end
		end
	end
	return count
end

-- Bus news: when a line's bus pulls in, every player hears of it, once per
-- visit (remembered in the save, so a reload doesn't say it again).
local function news()
	if not M.enabled() or M.option("BusNews", true) == false then return end
	M.ensureAutoStops()
	local _, arrive, wait = M.schedule()
	local windowDay = M.dayIndex() - (M.hour() < arrive and 1 or 0)
	local said = ModData.getOrCreate("MapToMapBus")
	said.news = said.news or {}
	local maps
	for _, lineId in ipairs(M.lineOrder) do
		if M.lineEnabled(lineId) and M.isBoarding(lineId) and said.news[lineId] ~= windowDay then
			maps = maps or M.loadedMaps()
			local count = newsStopCount(lineId, maps)
			if count > 0 then
				local args = { line = lineId, ["until"] = arrive + wait, stops = count }
				if isServer() then
					sendServerCommand(M.MOD_ID, "news", args)
				else
					triggerEvent("OnServerCommand", M.MOD_ID, "news", args)
				end
				said.news[lineId] = windowDay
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
