-- Map to Map Bus: bus stop menu, the ride itself, and arrival.
require "MapToMapBus/MapToMapBus_Core"
require "MapToMapBus/MapToMapBus_Booths"
require "MapToMapBus/MapToMapBus_Timetable"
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
-- Each stat's rate an hour on the bus (sandbox Toll*PerHour; the defaults are an ordinary day's).
local function perHour()
	return {
		HUNGER = tonumber(M.option("TollHungerPerHour", 0.015)) or 0.015,
		THIRST = tonumber(M.option("TollThirstPerHour", 0.025)) or 0.025,
		FATIGUE = tonumber(M.option("TollFatiguePerHour", 0.02)) or 0.02,
		BOREDOM = tonumber(M.option("TollBoredomPerHour", 1.5)) or 1.5,
	}
end

-- Scaled by the sandbox Ride toll (percent; 0 turns it off).
local function rideCost(player, hours)
	local toll = (tonumber(M.option("RideToll", 100)) or 100) / 100
	hours = hours * toll
	if hours <= 0 or not CharacterStat then return end
	local stats = player:getStats()
	for key, rate in pairs(perHour()) do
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
	local function try(dx, dy)
		local sq = cell:getGridSquare(x + dx, y + dy, z)
		local floor = sq and sq:getFloor()
		if floor and sq:isFree(false) and not floor:hasProperty(IsoFlagType.water) then
			if sq:isOutside() then return sq end
			indoors = indoors or sq
		end
	end
	-- Ring by ring outwards, each ring's edge only.
	local found = try(0, 0)
	if found then return found end
	for r = 1, 30 do
		for d = -r, r do
			found = try(d, -r) or try(d, r)
			if found then return found end
		end
		for d = -r + 1, r - 1 do
			found = try(-r, d) or try(r, d)
			if found then return found end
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

-- On a server, the rider's own client drops its god and ghost modes first,
-- before asking the server to let them go. Otherwise its next packets would
-- still carry them after the server switched them off, and the server's
-- anti-cheat kicks a player whose packets claim powers they no longer have.
-- Turning them off on our own side is always allowed.
local function dropSafeHere(p)
	if not isClient() then return end
	-- The forced form: the plain setGodMod(false) does nothing for a player who
	-- isn't an admin (it checks the role's ToggleGodModHimself).
	pcall(function() p:setGodMod(false, true) end)
	pcall(function() p:setGhostMode(false, true) end)
end

-- On a server the server does it (it owns the player): see the ticket office.
local function protect(p, on)
	-- The rider's body waits too: wounds don't bleed or heal, infection doesn't
	-- grow, from boarding until they're off the bus (see BodyPause.java).
	if MapToMapBusJava and MapToMapBusJava.pauseBody then pcall(MapToMapBusJava.pauseBody, p, on and true or false) end
	if isClient() then
		if not on then dropSafeHere(p) end
		sendClientCommand(p, M.MOD_ID, "protect", { on = on, playerNum = p:getPlayerNum() })
		return
	end
	if on then
		local ok, v = pcall(function() return p:isGhostMode() end)
		trip.wasGhost = ok and v or false
		ok, v = pcall(function() return p:isGodMod() end)
		trip.wasGod = ok and v or false
	end
	pcall(function() p:setGhostMode(on or trip.wasGhost) end)
	pcall(function() p:setGodMod(on or trip.wasGod) end)
end

-- The fare is taken and given back by the ticket office (server side, so a
-- server's inventory agrees), by the ticket it issued. Once per ticket.
local function refund(p, ticket)
	if not ticket or (trip and trip.refunded) then return end
	if trip and trip.ticket == ticket then trip.refunded = true end
	dropSafeHere(p)   -- a refund lets the rider go on the server
	sendClientCommand(p, M.MOD_ID, "refund", { ticket = ticket, playerNum = p:getPlayerNum() })
end

local function closeTicket(p, ticket)
	if ticket then dropSafeHere(p) end
	if ticket then sendClientCommand(p, M.MOD_ID, "done", { ticket = ticket, playerNum = p:getPlayerNum() }) end
end

-- During the arrival grace, ghost mode keeps new zombies from noticing the
-- rider, but ones already close (the horn draws them to the stop) would still
-- crowd round and pin them. So every zombie near the rider drops its target
-- and stands idle until the grace is over; then they are let go.
local function calmRadius()
	return math.max(0, tonumber(M.option("GraceCalmRadius", 18)) or 18)
end

local function calm(p)
	if isClient() then return end   -- on a server, the server calms them
	local list = getCell():getZombieList()
	local px, py = p:getX(), p:getY()
	local CALM_RADIUS = calmRadius()
	-- For the first seconds after arrival the ones right round the rider are
	-- cleared away (scattered by the bus); see sandbox Arrival: clear zombies.
	local okT, nowT = pcall(getTimestampMs)
	local clearing = trip.clearUntil and okT and nowT < trip.clearUntil
	local CLEAR = math.max(0, tonumber(M.option("ArrivalClearRadius", 8)) or 8)
	local doomed = {}
	local maxCalmed = math.max(0, tonumber(M.option("CalmMax", 400)) or 400)
	local calmedCount = trip.calmedCount or 0
	for i = 0, list:size() - 1 do
		local zed = list:get(i)
		if clearing and zed and not zed:isDead() and math.abs(zed:getX() - px) < CLEAR and math.abs(zed:getY() - py) < CLEAR then
			table.insert(doomed, zed)
			zed = nil
		end
		if zed and not zed:isDead() and math.abs(zed:getX() - px) < CALM_RADIUS and math.abs(zed:getY() - py) < CALM_RADIUS
				and not (zed:hasModData() and zed:getModData().MapToMapBus) then
			if trip.calmed[zed] ~= nil then
				pcall(function() zed:setTarget(nil) end)
			elseif calmedCount < maxCalmed then
				pcall(function() zed:setTarget(nil) end)
				local wasUseless = false
				pcall(function() wasUseless = zed:isUseless() == true end)
				trip.calmed[zed] = wasUseless
				calmedCount = calmedCount + 1
				pcall(function() zed:setUseless(true) end)
			end
		end
	end
	trip.calmedCount = calmedCount
	for _, zed in ipairs(doomed) do
		if M.removeZombie then M.removeZombie(zed) else
			pcall(function() zed:removeFromWorld() end)
			pcall(function() zed:removeFromSquare() end)
		end
	end
end

local function release()
	if not trip or not trip.calmed then return end
	for zed, wasUseless in pairs(trip.calmed) do
		pcall(function() zed:setUseless(wasUseless) end)
	end
	trip.calmed, trip.calmedCount = nil, nil
end

-- Put the rider at x,y,z. On a server the server moves them (as an admin
-- teleport, which anti-cheat knows), and only to their ticket's stop.
local function moveTo(p, x, y, z)
	-- Got into a car while aboard (E next to one): out of it first, or the rider
	-- arrives seated in a car left behind on the other map.
	local v = p:getVehicle()
	if v then
		pcall(function() v:exit(p) end)
		pcall(function() p:setVehicle(nil) end)
	end
	if isClient() then
		sendClientCommand(p, M.MOD_ID, "move", { x = x, y = y, z = z, playerNum = p:getPlayerNum() })
	else
		p:teleportTo(x, y, z)
		if M.markArrived then M.markArrived(p) end
	end
end

local function stopTrip(p)
	release()
	protect(p, false)
	if trip and not trip.refunded then closeTicket(p, trip.ticket) end
	trip = nil
	Events.OnTick.Remove(onTick)
end

local function nowMs()
	local ok, ms = pcall(getTimestampMs)
	return ok and ms or nil
end

-- After a ride the rider stays unseen and unhurt a little longer (sandbox
-- Arrival grace), to get their bearings before the dead notice them.
local function startGrace(p)
	local secs = tonumber(M.option("ArrivalGraceSeconds", 10)) or 10
	local now = nowMs()
	-- The bus honks that it's in (on a server the server does it, on "landed").
	if isClient() then
		sendClientCommand(p, M.MOD_ID, "landed", { playerNum = p:getPlayerNum() })
	elseif M.arrivalHorn then
		pcall(M.arrivalHorn, trip.stop.id)
	end
	if secs <= 0 or not now then return stopTrip(p) end
	-- Keep the zombies already calmed while the screen was up: release() must
	-- give each one back its own state, or it would stand idle for good.
	trip.phase, trip.t, trip.graceEnd = "grace", 0, now + secs * 1000
	-- The rider steps off now: 10 more seconds of clearing round them.
	trip.clearUntil = now + (tonumber(M.option("StepOffClearSeconds", 10)) or 10) * 1000
	trip.calmed = trip.calmed or {}
	calm(p)
	HaloTextHelper.addGoodText(p, getText("IGUI_MapToMapBus_Grace", secs))
end

-- The ride is over. While the Java screen is still up (it stays for the ride's
-- minimum length, or fades at once after a failure), the rider stays a ghost:
-- the "landed" phase waits for the screen to go, then a safe arrival gets its
-- grace before the rider is back to normal.
local function finish(p, ok, reason)
	if trip.overlay then trip.overlay.target = 0 end
	if trip.java then MapToMapBusJava.arrived(not ok) end
	trip.ok = ok
	if not ok then
		-- A mount given up on (timeout, error): its workers stop and its parsed cells are let go.
		if trip.mount and MapToMapBusJava and MapToMapBusJava.mountCancel then pcall(MapToMapBusJava.mountCancel) end
		refund(p, trip.ticket)
		if reason ~= "" then HaloTextHelper.addBadText(p, getText(reason or "IGUI_MapToMapBus_AddFailed")) end
	end
	if trip.java and MapToMapBusJava.screenUp() then
		trip.phase, trip.t = "landed", 0
	elseif ok then
		startGrace(p)
	else
		stopTrip(p)
	end
end

-- Waiting aboard for the bus to leave: the countdown on the ride screen.
local function waitText()
	local left = math.max(0, math.ceil(((trip.leaveAt or 0) - (nowMs() or 0)) / 1000))
	local key = ""
	pcall(function() key = Keyboard.getKeyName(getCore():getKey("Interact")) end)
	return getText("IGUI_MapToMapBus_Waiting", string.format("%d:%02d", math.floor(left / 60), left % 60), key)
end

local function showWait()
	local text = waitText()
	if trip.java and MapToMapBusJava.rideNote then pcall(MapToMapBusJava.rideNote, text) end
	if trip.overlay then trip.overlay.text = text end
end

-- The bus pulls away: the ride proper starts.
local function pullAway()
	if trip.java and MapToMapBusJava.rideHold then pcall(MapToMapBusJava.rideHold, false) end
	if trip.java and MapToMapBusJava.rideNote then pcall(MapToMapBusJava.rideNote, "") end
	if trip.overlay then trip.overlay.text = trip.rideText end
	trip.phase, trip.t, trip.boardAt = "board", 0, nil
end

-- Getting off before the bus leaves: the fare comes back.
local function getOff()
	local p = trip.player
	HaloTextHelper.addGoodText(p, getText("IGUI_MapToMapBus_GotOff"))
	finish(p, false, "")
end

local function tick()
	local p = trip.player
	trip.t = trip.t + 1
	-- Killed mid-ride (an admin, another mod): the ride ends with them.
	local dead = false
	pcall(function() dead = p:isDead() end)
	if dead then return stopTrip(p) end
	if trip.phase == "wait" then
		if trip.t % 30 == 1 then showWait() end
		-- The server sends the bus off; if that never comes, give up a minute late (refunded).
		if (nowMs() or 0) > (trip.leaveAt or 0) + (tonumber(M.option("DepartGiveUpSeconds", 60)) or 60) * 1000 then
			return finish(p, false, "IGUI_MapToMapBus_AddFailed")
		end
	elseif trip.phase == "landed" then
		trip.calmed = trip.calmed or {}
		if trip.t % 10 == 0 then calm(p) end
		if not MapToMapBusJava.screenUp() or trip.t > 60 * 60 * 6 then
			if trip.ok then startGrace(p) else stopTrip(p) end
		end
	elseif trip.phase == "grace" then
		local now = nowMs()
		if trip.t % 10 == 0 then calm(p) end
		if not now or now >= trip.graceEnd then
			HaloTextHelper.addBadText(p, getText("IGUI_MapToMapBus_GraceOver"))
			stopTrip(p)
		end
	elseif trip.phase == "board" then
		-- The Java screen fades itself in over 0.6 s; the Lua overlay reports its own alpha.
		trip.boardAt = trip.boardAt or nowMs() or 0
		local covered = (trip.overlay and trip.overlay.alpha >= 1)
			or (not trip.overlay and (nowMs() or 0) - trip.boardAt >= 700)
		if covered then
			trip.phase, trip.t, trip.mountAt = trip.mount and "mounting" or "teleport", 0, nowMs() or 0
		end
	elseif trip.phase == "mounting" then
		local state = MapToMapBusJava.mountState()
		if state == "parsed" then
			local err = MapToMapBusJava.mountCommit()
			if err ~= "" then return finish(p, false, err) end
			trip.phase, trip.t = "teleport", 0
		elseif string.sub(state, 1, 5) == "error" or (nowMs() or 0) - (trip.mountAt or 0) > 20 * 60 * 1000 then
			print("[MapToMapBus] mount failed: " .. tostring(state))
			return finish(p, false, "IGUI_MapToMapBus_AddFailed")
		end
	elseif trip.phase == "teleport" then
		moveTo(p, trip.stop.x + 0.5, trip.stop.y + 0.5, trip.stop.z)
		trip.arrivedHere = true
		trip.phase, trip.t, trip.arriveUntil = "arrive", 0, (nowMs() or 0) + (tonumber(M.option("LandingWaitSeconds", 15)) or 15) * 1000
	elseif trip.phase == "arrive" then
		local sq = landing(trip.stop.x, trip.stop.y, trip.stop.z)
		-- Up to 15 s of real time for the ground to stream in (a server's teleport can take a while).
		if sq or (nowMs() or 0) >= trip.arriveUntil then
			if sq then moveTo(p, sq:getX() + 0.5, sq:getY() + 0.5, sq:getZ()) end
			trip.clearUntil = math.huge   -- the landing spot is kept clear until the rider steps off, then 10 s more
			-- Behind the ride screen, wait for the stop's booth (and its bus, if
			-- one is due) to be put up, so they are there when it lifts.
			sendClientCommand(p, M.MOD_ID, "arriving", { stop = trip.stop.id, playerNum = p:getPlayerNum() })
			-- The rider is there, hidden and safe behind the ride screen, from the
			-- start of the ride. Wait for the stop's booth and bus for as long as
			-- the screen is up anyway (the whole shortest ride), and up to 30 s
			-- past it (a server streams a never-visited stop in slowly), so both
			-- are in place when the screen lifts.
			local now = nowMs() or 0
			local rideEnd = (trip.boardAt or now) + (tonumber(M.option("MinRideSeconds", 60)) or 60) * 1000
			trip.phase, trip.t = "settle", 0
			local hold = (tonumber(M.option("StopHoldSeconds", 30)) or 30) * 1000
			trip.settleUntil = math.max(now + math.min(hold, isClient() and 15000 or 3500), rideEnd + hold)
			if trip.java and MapToMapBusJava.rideNote then
				pcall(MapToMapBusJava.rideNote, getText("IGUI_MapToMapBus_Securing", trip.stop.name))
			end
		end
	elseif trip.phase == "settle" then
		local stop = trip.stop
		trip.calmed = trip.calmed or {}
		if trip.t % 10 == 0 then calm(p) end
		-- Checked every 10 ticks, as calm: busDue walks the lines and their stops.
		if trip.t % 10 == 0 or trip.ready == nil then
			local booths = M.option("Booths", true) ~= false
			trip.ready = (not booths or stop.booth) and (not stop.booth or not M.busDue(stop) or M.busInBay(stop)) or false
		end
		local ready = trip.ready
		-- Until settleUntil (the ride's shortest time plus a little): a stop that
		-- can't have a booth doesn't hold the rider past that.
		local now = nowMs()
		if ready or not now or now >= trip.settleUntil then
			if trip.java and MapToMapBusJava.rideNote then pcall(MapToMapBusJava.rideNote, "") end
			-- The booth may have gone up since we landed: stand at its kerb.
			local sq = stop.booth and landing(stop.x, stop.y, stop.z)
			if sq then moveTo(p, sq:getX() + 0.5, sq:getY() + 0.5, sq:getZ()) end
			-- On a server the ticket office moves the rider; if it refused (no open ticket
			-- after a restart, out of reach), they never left: that is no arrival.
			if isClient() and (math.abs(p:getX() - stop.x) > 60 or math.abs(p:getY() - stop.y) > 60) then
				print("[MapToMapBus] never reached " .. tostring(stop.id) .. ": the ride failed")
				return finish(p, false, "IGUI_MapToMapBus_AddFailed")
			end
			rideCost(p, trip.hours)
			if trip.java and M.option("AdvanceClock", true) ~= false then pcall(MapToMapBusJava.advanceClock, trip.hours) end
			HaloTextHelper.addGoodText(p, getText("IGUI_MapToMapBus_Arrived", trip.stop.name))
			finish(p, true)
		end
	end
end

-- While the ride screen is up, W/S or the up/down arrows steer its bus.
-- Single player only: on a server riders share a bus, so nobody takes the wheel.
local function keyDown(k)
	local ok, down = pcall(isKeyDown, k)
	return ok and down
end

local function steerKeys()
	if isClient() then return end
	if not (trip and trip.java and MapToMapBusJava.rideSteer and Keyboard) then return end
	local dir = 0
	if keyDown(Keyboard.KEY_W) or keyDown(Keyboard.KEY_UP) then dir = dir - 1 end
	if keyDown(Keyboard.KEY_S) or keyDown(Keyboard.KEY_DOWN) then dir = dir + 1 end
	if dir ~= trip.steer then
		trip.steer = dir
		pcall(MapToMapBusJava.rideSteer, dir)
	end
end

-- A ride must always end: an error mid-ride refunds the fare and lets the rider go.
onTick = function()
	if not trip then return end
	pcall(steerKeys)
	local ok, err = pcall(tick)
	if not ok and trip then
		print("[MapToMapBus] ride stopped by an error: " .. tostring(err))
		local p = trip.player
		-- A ride that already got there keeps its fare; one that didn't is
		-- refunded once. Either way the rider is let go now.
		if not trip.ok then
			pcall(refund, p, trip.ticket)
			pcall(function() HaloTextHelper.addBadText(p, getText("IGUI_MapToMapBus_AddFailed")) end)
		end
		if trip.java then pcall(function() MapToMapBusJava.arrived(not trip.ok) end) end
		if trip.overlay then trip.overlay.target = 0 end
		stopTrip(p)
	end
end

local function depart(player, stop, line, from, ticket, leaveIn)
	if trip then
		-- Already riding (the office refuses a second ticket, but be safe): give it back.
		return sendClientCommand(player, M.MOD_ID, "refund", { ticket = ticket, playerNum = player:getPlayerNum() })
	end
	local java = MapToMapBusJava ~= nil
	local loaded = M.stopLoaded(stop)
	if not loaded and not java then
		sendClientCommand(player, M.MOD_ID, "refund", { ticket = ticket, playerNum = player:getPlayerNum() })
		return HaloTextHelper.addBadText(player, getText("IGUI_MapToMapBus_NeedJava"))
	end
	trip = { player = player, stop = stop, line = line, phase = leaveIn and "wait" or "board", t = 0, java = java,
		mount = not loaded, hours = M.tripHours(from, stop), ticket = ticket,
		leaveAt = leaveIn and (nowMs() or 0) + leaveIn * 1000 }
	protect(player, true)
	-- From here the ride's own tick ends it, whatever happens below.
	Events.OnTick.Add(onTick)
	if java then
		-- The translator requires arguments. Pass the tokens Java fills as the ride advances.
		if MapToMapBusJava.rideWords then
			pcall(MapToMapBusJava.rideWords, getText("IGUI_MapToMapBus_RS_Now"), getText("IGUI_MapToMapBus_RS_Riding", "%1"),
				getText("IGUI_MapToMapBus_RS_To", "%1"), getText("IGUI_MapToMapBus_RS_Boarding", "%1"), getText("IGUI_MapToMapBus_RS_Road", "%1"),
				getText("IGUI_MapToMapBus_RS_Pulling", "%1"), getText("IGUI_MapToMapBus_RS_Back"), getText("IGUI_MapToMapBus_RS_LeftH", "%1", "%2"),
				getText("IGUI_MapToMapBus_RS_LeftM", "%1"))
		end
		-- The stops' own names ("Louisville, KY"), not their maps' titles: all of
		-- vanilla Kentucky is one map called "Muldraugh, KY".
		local fromName = from and from.name or ""
		-- The ride screen's font draws Latin only: other scripts get the line's own motto.
		local motto = M.motto(line)
		if not M.pixelSafe(motto) then motto = line.motto or "" end
		MapToMapBusJava.rideBegin(line.id, line.name, motto, fromName, stop.name,
			stop.name, getGameTime():getTimeOfDay(), trip.hours, tonumber(M.option("MinRideSeconds", 60)) or 60)
		-- Between maps the ride screen's road leaves town and crosses country; within one it stays in town.
		if MapToMapBusJava.rideMiles then
			pcall(MapToMapBusJava.rideMiles, M.rideKm(from, stop) * M.MILES_PER_KM)
		end
		if MapToMapBusJava.rideCrossMap then
			MapToMapBusJava.rideCrossMap(from ~= nil and from.map ~= stop.map)
		end
		-- Waiting for passengers: the bus stands at the stop until it leaves.
		if leaveIn and MapToMapBusJava.rideHold then
			MapToMapBusJava.rideHold(true)
			showWait()
		end
		if trip.mount then
			local dirs = table.concat(M.worldDirs(stop.map), ";")
			MapToMapBusJava.prefetch(dirs)
			local err = MapToMapBusJava.mountStart(dirs)
			if err ~= "" then return finish(player, false, err) end
		end
	else
		trip.rideText = getText("IGUI_MapToMapBus_Riding", line.name, stop.name)
		local overlay = Ride:new(trip.rideText)
		overlay:initialise()
		overlay:addToUIManager()
		trip.overlay = overlay
		if leaveIn then showWait() end
	end
end

local function onServerCommand(module, command, args)
	if module ~= M.MOD_ID then return end
	-- Split-screen: the reply names which local player bought the ticket.
	local player = args and args.playerNum and getSpecificPlayer(args.playerNum) or getPlayer()
	if not player then return end
	if command == "departures" then
		-- What is waiting for passengers where (for the stop menu).
		M.waiting = {}
		local now = nowMs() or 0
		for _, d in ipairs(type(args.list) == "table" and args.list or {}) do
			M.waiting[tostring(d.stop) .. "|" .. tostring(d.line)] = { leaveAt = now + (tonumber(d.leaveIn) or 0) * 1000,
				aboard = tonumber(d.aboard) or 0 }
		end
		return
	end
	if command == "depart" and trip and trip.phase == "wait" and trip.ticket == args.ticket then
		return pullAway()   -- the bus we sit in leaves
	end
	if command == "depart" or command == "boarding" then
		local stop, line = M.stops[args.to], M.lines[args.line]
		if stop and line then
			depart(player, stop, line, M.stops[args.from], args.ticket,
				command == "boarding" and math.max(1, tonumber(args.leaveIn) or 1) or nil)
		else
			print("[MapToMapBus] ticket " .. tostring(args.ticket) .. " for an unknown stop or line ("
				.. tostring(args.to) .. ", " .. tostring(args.line) .. "): refunded")
			sendClientCommand(player, M.MOD_ID, "refund", { ticket = args.ticket, playerNum = player:getPlayerNum() })
		end
	elseif command == "ended" then
		-- The ticket office ended this ride (walked off the stop, kept safe too long):
		-- stop here, without asking for a refund it has already settled.
		if trip and trip.ticket == args.ticket and not trip.arrivedHere then
			trip.refunded = true
			finish(trip.player, false, type(args.reason) == "string" and args.reason or "")
		end
	elseif command == "moveSelf" then
		-- The server has no Java side to move us: move ourselves, as in single player.
		pcall(function() player:teleportTo(args.x, args.y, args.z) end)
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

-- What a ride is, for its tooltip: the line's motto and route, the fare, the
-- distance and time on the road, and when it gets in.
local function rideDetails(from, to, line, fare)
	local out = {}
	local motto = M.motto(line)
	if motto ~= "" then table.insert(out, motto) end
	table.insert(out, getText("IGUI_MapToMapBus_Route_" .. (line.kind or "any")))
	table.insert(out, getText("IGUI_MapToMapBus_Fare", fare))
	-- Miles only: on a server the clock doesn't move for a ride, so hours would mislead.
	table.insert(out, getText("IGUI_MapToMapBus_Trip", string.format("%.0f", M.rideKm(from, to) * M.MILES_PER_KM)))
	local hours = M.tripHours(from, to)
	if M.option("AdvanceClock", true) == false or isClient() then
		table.insert(out, getText("IGUI_MapToMapBus_NoClock"))
	else
		local at = M.hour() + hours
		local days = math.floor(at / 24)
		local h = at % 24
		local when = string.format("%02d:%02d", math.floor(h), math.floor((h % 1) * 60))
		if days == 1 then when = when .. getText("IGUI_MapToMapBus_NextDay")
		elseif days > 1 then when = when .. getText("IGUI_MapToMapBus_LaterDay", days) end
		table.insert(out, getText("IGUI_MapToMapBus_ArrivesAt", when))
	end
	local grace = tonumber(M.option("ArrivalGraceSeconds", 10)) or 10
	if grace > 0 then table.insert(out, getText("IGUI_MapToMapBus_GraceNote", grace)) end
	local parts = {}
	for _, s in ipairs(out) do if s then table.insert(parts, s) end end
	return table.concat(parts, " <LINE> ")
end

local itemNames = {}   -- fare item type -> its display name (looked up once)

local function fareText(lineId, from, to)
	local itemType, count = M.fare(lineId, from, to)
	if count <= 0 then return getText("IGUI_MapToMapBus_Free") end
	local name = itemNames[itemType]
	if not name then
		local script = getScriptManager():FindItem(itemType)
		name = script and script:getDisplayName() or itemType
		itemNames[itemType] = name
	end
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
	sub:addOption(getText("IGUI_MapToMapBus_TT_Open"), playerNum, M.openTimetable, stop)
	local any = false
	local funds, worldCheck = {}, {}

	for _, lineId in ipairs(M.linesAt(stop)) do
		local line = M.lines[lineId]
		if line and M.lineEnabled(lineId) then
			any = true
			local dests = M.destinations(stop, lineId)
			local waiting = M.waiting and M.waiting[stop.id .. "|" .. lineId]
			if waiting and (nowMs() or 0) > waiting.leaveAt + 5000 then waiting = nil end
			if waiting and #dests > 0 then
				local left = math.max(0, math.ceil((waiting.leaveAt - (nowMs() or 0)) / 1000))
				local o = sub:addOption(getText("IGUI_MapToMapBus_Leaves", line.name,
					string.format("%d:%02d", math.floor(left / 60), left % 60), waiting.aboard))
				o.notAvailable = true
			end
			if #dests == 0 then
				local o = sub:addOption(getText("IGUI_MapToMapBus_NoDest", line.name))
				o.notAvailable = true
			elseif M.isBoarding(lineId) or waiting then
				local maps = M.loadedMaps()
				for _, dest in ipairs(dests) do
					-- Fares go by distance: each ride its own price, in the menu as well.
					-- The rider's money is counted once per menu (not per destination).
					local item, cost = M.fare(lineId, stop, dest)
					funds[item] = funds[item] or M.fareFunds(player, item)
					local paid = cost <= 0 or funds[item] >= cost
					local fare = fareText(lineId, stop, dest)
					local o = sub:addOption(getText("IGUI_MapToMapBus_RideFare", line.name, dest.name, fare), player, onRide, stop, dest, lineId)
					local tip = ISWorldObjectContextMenu.addToolTip()
					tip.description = rideDetails(stop, dest, line, fare)
					local blocked
					if not M.stopLoaded(dest, maps) then
						-- Another world: say so, and ask the Java side before the fare is taken.
						tip.description = tip.description .. " <LINE> " .. getText("IGUI_MapToMapBus_OtherWorld")
						-- One check per world per menu (it lists that world's map folders).
						local dirs = table.concat(M.worldDirs(dest.map), ";")
						if worldCheck[dirs] == nil then
							worldCheck[dirs] = MapToMapBusJava and MapToMapBusJava.check(dirs) or "IGUI_MapToMapBus_NeedJava"
						end
						blocked = worldCheck[dirs]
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
					local _, arrive, wait = M.schedule()
					text = getText("IGUI_MapToMapBus_Next", line.name, inDays == 0 and getText("IGUI_MapToMapBus_Today")
						or inDays == 1 and getText("IGUI_MapToMapBus_Tomorrow")
						or getText("IGUI_MapToMapBus_InDays", inDays), hourText(arrive), hourText(arrive + wait))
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
	-- The parked bus is a vehicle: the game picks it from under the mouse.
	if not stop and IsoObjectPicker and IsoObjectPicker.Instance then
		local ok, v = pcall(function() return IsoObjectPicker.Instance:PickVehicle(getMouseXScaled(), getMouseYScaled()) end)
		if ok and v then stop = M.vehicleStop(v) end
	end
	fillMenu(playerNum, context, stop)
end)

-- The parked bus is scenery: none of the game's vehicle menus (mechanics,
-- towing, washing) apply to it. Its own menu is the bus stop's (above).
-- The stop a player is at: a booth tile or the parked bus within reach.
local function stopInReach(player)
	local cell = getCell()
	local px, py, pz = math.floor(player:getX()), math.floor(player:getY()), player:getZ()
	for dy = -2, 2 do
		for dx = -2, 2 do
			local sq = cell:getGridSquare(px + dx, py + dy, pz)
			if sq then
				local objs = sq:getObjects()
				for i = 0, objs:size() - 1 do
					local stop = M.objectStop(objs:get(i))
					if stop then return stop end
				end
				local v = sq:getVehicleContainer()
				local stop = v and M.vehicleStop(v)
				if stop then return stop end
			end
		end
	end
end

-- Open the bus stop menu at the player, as a right-click would.
function M.openStopMenu(playerNum, stop)
	local player = getSpecificPlayer(playerNum)
	if not player or not stop then return false end
	local x, y = isoToScreenX(playerNum, player:getX(), player:getY(), player:getZ()),
		isoToScreenY(playerNum, player:getX(), player:getY(), player:getZ())
	local context = ISContextMenu.get(playerNum, x, y)
	fillMenu(playerNum, context, stop)
	if context.numOptions <= 1 then context:setVisible(false) return false end
	if JoypadState and JoypadState.players[playerNum + 1] then
		pcall(function()
			context.mouseOver = 1
			setJoypadFocus(playerNum, context)
		end)
	end
	return true
end

Events.OnKeyPressed.Add(function(key)
	local ok, isInteract = pcall(function() return getCore():isKey(KeybindId.INTERACT, key) end)
	if not ok then isInteract = key == getCore():getKey("Interact") end
	if not isInteract then return end
	if trip and trip.phase == "wait" then return getOff() end
	for i = 0, getNumActivePlayers() - 1 do
		local p = getSpecificPlayer(i)
		if p and not p:isDead() and not p:getVehicle() and not trip then
			local stop = stopInReach(p)
			if stop then M.openStopMenu(i, stop) return end
		end
	end
end)

local function hookVehicleMenus()
	if not ISVehicleMenu or ISVehicleMenu.mapToMapBusHooked then return end
	ISVehicleMenu.mapToMapBusHooked = true
	local fillOutside = ISVehicleMenu.FillMenuOutsideVehicle
	ISVehicleMenu.FillMenuOutsideVehicle = function(player, context, vehicle, test)
		if M.isBusVehicle(vehicle) then return end
		return fillOutside(player, context, vehicle, test)
	end
	local radial = ISVehicleMenu.showRadialMenuOutside
	ISVehicleMenu.showRadialMenuOutside = function(playerObj)
		local ok, v = pcall(ISVehicleMenu.getVehicleToInteractWith, playerObj)
		if ok and M.isBusVehicle(v) then
			-- The vehicle interact on the bus opens the bus stop menu instead.
			M.openStopMenu(playerObj:getPlayerNum(), M.vehicleStop(v))
			return
		end
		return radial(playerObj)
	end
	local mechanic = ISVehicleMenu.onMechanic
	ISVehicleMenu.onMechanic = function(playerObj, vehicle)
		if M.isBusVehicle(vehicle) then return end
		return mechanic(playerObj, vehicle)
	end
end
Events.OnGameStart.Add(hookVehicleMenus)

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

local announced = {}  -- stop id -> line id -> most recent service day

Events.EveryOneMinute.Add(function()
	if not M.enabled() or M.option("Announce", true) == false then return end
	local player = getPlayer()
	if not player or trip then return end
	local stop = M.stopNear(player:getX(), player:getY())
	if not stop then return end
	local days = announced[stop.id] or {}
	announced[stop.id] = days
	-- One announcement per boarding window, even when it runs past midnight.
	local _, arrive = M.schedule()
	local windowDay = M.dayIndex() - (M.hour() < arrive and 1 or 0)
	for _, lineId in ipairs(M.linesAt(stop)) do
		if days[lineId] ~= windowDay and M.isBoarding(lineId) and #M.destinations(stop, lineId) > 0 then
			days[lineId] = windowDay
			HaloTextHelper.addGoodText(player, getText("IGUI_MapToMapBus_Here", M.lines[lineId].name))
		end
	end
end)
